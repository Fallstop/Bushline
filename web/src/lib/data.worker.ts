/// <reference lib="webworker" />
// Loads the DOC, DOC guide and place-name datasets off the main thread:
// verifies and parses them, hands the map slim copies to draw, and answers
// searches and detail lookups from the full records.

import { dataset, datasetFile, type Record } from './api';
import { distance, fold, fromHere, type LngLat } from './geo';
import type { WalkDetail } from './guide';
import * as guide from './guideIndex';
import type { DatasetInfo, DocDetail, DocFeature, DocKind, Place, SearchHit } from './types';

declare const self: DedicatedWorkerGlobalScope;

const docs = new Map<string, DocFeature & { at: LngLat; bounds: [number, number, number, number]; folded: string }>();
let places: (Place & { folded: string })[] = [];

const KIND_LABEL = { tracks: 'track', huts: 'hut', campsites: 'campsite' } as const;
const char = (f: DocFeature, key: string) => f.properties.characteristics?.[key]?.find((v) => v != null) ?? undefined;

/** DOC's track category folded into the three ways the map draws a track (DocMapFiles.trackClass). */
function trackClass(category?: string | null) {
  if (category === 'Route') return 'route';
  if (['Easy access (wheelchair)', 'Short walk', 'Walking track', 'Great walk/easy tramping track'].includes(category ?? '')) return 'walk';
  return 'tramp';
}

function lines(f: DocFeature): LngLat[][] {
  const g = f.geometry;
  return g.type === 'Point' ? [[g.coordinates]] : g.type === 'LineString' ? [g.coordinates] : g.coordinates;
}

function bounds(f: DocFeature): [number, number, number, number] {
  const b: [number, number, number, number] = [180, 90, -180, -90];
  for (const line of lines(f)) for (const [x, y] of line) {
    b[0] = Math.min(b[0], x); b[1] = Math.min(b[1], y); b[2] = Math.max(b[2], x); b[3] = Math.max(b[3], y);
  }
  return b;
}

function midpoint(f: DocFeature): LngLat {
  const all = lines(f).flat();
  return all[Math.floor(all.length / 2)];
}

const round = (v: number) => Math.round(v * 1e6) / 1e6;
const roundLine = (l: LngLat[]) => l.map(([x, y]) => [round(x), round(y)]);

/** The map draws only what it styles by: MapLibre copies every property into every tile it cuts. */
function slim(kind: DocKind, f: DocFeature) {
  const p: { [k: string]: unknown } = { assetId: f.properties.assetId, name: f.properties.name };
  let geometry: unknown = f.geometry;
  if (kind === 'tracks') {
    p.class = trackClass(char(f, 'WEB_CATEGORY_TRACK'));
    if (char(f, 'USER_STATUS') === 'CLSD') p.closed = true;
    geometry = { type: 'MultiLineString', coordinates: lines(f).map(roundLine) };
  }
  return { type: 'Feature', id: undefined, properties: p, geometry };
}

function hit(f: DocFeature & { at: LngLat; bounds: [number, number, number, number] }, from: LngLat): SearchHit {
  const kind = KIND_LABEL[f.properties.kind];
  return { kind, id: f.id, name: f.properties.name, detail: fromHere(from, f.at), at: f.at, bounds: kind === 'track' ? f.bounds : undefined };
}

function lengthOf(f: DocFeature) {
  let m = 0;
  for (const line of lines(f)) for (let i = 1; i < line.length; i++) m += distance(line[i - 1], line[i]);
  return m;
}

async function loadDoc(r: Record) {
  const d = await dataset(r);
  const info: DatasetInfo = { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution };
  const kinds: DocKind[] = ['tracks', 'huts', 'campsites'];
  await Promise.all(
    kinds.map(async (kind) => {
      const file = d.files.find((f) => f.id === kind);
      if (!file) return;
      const fc = await datasetFile<{ features: DocFeature[] }>(file);
      for (const f of fc.features) {
        f.properties.kind = kind;
        docs.set(f.id, Object.assign(f, { at: kind === 'tracks' ? midpoint(f) : (f.geometry.coordinates as LngLat), bounds: bounds(f), folded: fold(f.properties.name ?? '') }));
      }
      // As JSON in a Blob: MapLibre's worker parses it, so the page's thread never clones megabytes of features.
      const json = JSON.stringify({ type: 'FeatureCollection', features: fc.features.map((f) => slim(kind, f)) });
      self.postMessage({ type: 'layer', kind, data: new Blob([json], { type: 'application/json' }) });
    }),
  );
  self.postMessage({ type: 'dataset', info });
}

async function loadPlaces(r: Record) {
  const d = await dataset(r);
  const file = d.files[0];
  const fc = await datasetFile<{ features: { id: string; geometry: { coordinates: LngLat }; properties: { name: string; type: string; district?: string; official: boolean } }[] }>(file);
  places = fc.features.map((f) => ({ id: f.id, name: f.properties.name, type: f.properties.type, district: f.properties.district, official: f.properties.official, at: f.geometry.coordinates, folded: fold(f.properties.name) }));
  self.postMessage({ type: 'dataset', info: { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution } satisfies DatasetInfo });
}

function search(q: string, from: LngLat): { doc: SearchHit[]; places: SearchHit[] } {
  const term = fold(q.trim());
  if (term.length < 2) return { doc: [], places: [] };
  const doc = [...docs.values()]
    .filter((f) => f.folded.includes(term))
    .map((f) => ({ hit: hit(f, from), d: distance(from, f.at) }))
    .concat(guide.searchWalks(term, from))
    .sort((a, b) => a.d - b.d)
    .slice(0, 30)
    .map((x) => x.hit);
  // Names that start with the term first, official names before others, then nearest.
  const found = places
    .map((p) => ({ p, rank: p.folded.startsWith(term) ? 0 : p.folded.includes(` ${term}`) ? 1 : p.folded.includes(term) ? 2 : -1 }))
    .filter((x) => x.rank >= 0)
    .map((x) => ({ ...x, d: distance(from, x.p.at) }))
    .sort((a, b) => a.rank - b.rank || Number(b.p.official) - Number(a.p.official) || a.d - b.d)
    .slice(0, 20)
    .map(({ p }) => ({ kind: 'place' as const, id: p.id, name: p.name, detail: [p.type, p.district].filter(Boolean).join(' · '), at: p.at }));
  return { doc, places: found };
}

function detail(id: string): DocDetail | null {
  const f = docs.get(id);
  if (!f) return null;
  const isTrack = f.properties.kind === 'tracks';
  let nearby: SearchHit[];
  if (isTrack) {
    // Huts and campsites within 400 m of a piece's ends (LinePages "Huts and campsites").
    const ends = lines(f).flatMap((l) => [l[0], l[l.length - 1]]);
    nearby = [...docs.values()]
      .filter((o) => o.properties.kind !== 'tracks' && ends.some((e) => distance(e, o.at) < 400))
      .map((o) => hit(o, f.at));
  } else nearby = hutsNear(f.at, id);
  const { at: _at, bounds: b, folded: _folded, ...feature } = f;
  return {
    feature: feature as DocFeature,
    bounds: b,
    lengthMetres: isTrack ? lengthOf(f) : undefined,
    nearby,
    guide: guide.places.get(id),
    alerts: guide.alertsFor(id),
    walks: isTrack ? guide.walksOn(lines(f), b) : undefined,
  };
}

/** The three huts or campsites nearest a point, within 5 km. */
function hutsNear(at: LngLat, except?: string): SearchHit[] {
  return [...docs.values()]
    .filter((o) => o.id !== except && o.properties.kind !== 'tracks')
    .map((o) => ({ o, d: distance(at, o.at) }))
    .filter((x) => x.d < 5000)
    .sort((a, b) => a.d - b.d)
    .slice(0, 3)
    .map(({ o }) => hit(o, at));
}

/** A DOC walk, the DOC tracks it runs along (or near its point), its alerts, and the huts near it. */
function walkDetail(id: string): WalkDetail | null {
  const w = guide.walks.get(id);
  if (!w) return null;
  const tracks = guide
    .tracksOf(w, (function* () {
      for (const f of docs.values()) if (f.properties.kind === 'tracks') yield { f, lines: lines(f), bounds: f.bounds };
    })())
    .map(({ f }) => ({ ...hit(f, w.at), detail: 'DOC track' }));
  return { id, walk: w.walk, at: w.at, lines: w.lines ?? undefined, bounds: w.bounds ?? undefined, tracks, nearby: hutsNear(w.at), alerts: guide.alertsFor(id) };
}

/** DOC huts, campsites and tracks within `radius` metres of a point, nearest first. */
function near(at: LngLat, radius: number, limit: number): SearchHit[] {
  return [...docs.values()]
    .map((f) => ({ f, d: distance(at, f.properties.kind === 'tracks' ? nearestOnLines(f, at) : f.at) }))
    .filter((x) => x.d < radius)
    .sort((a, b) => a.d - b.d)
    .slice(0, limit)
    .map(({ f }) => hit(f, at));
}

/** The vertex of a track nearest a point (a few metres off a true projection is fine for "nearby"). */
function nearestOnLines(f: DocFeature & { at: LngLat }, at: LngLat): LngLat {
  let best = f.at, bestD = Infinity;
  for (const line of lines(f)) for (const p of line) {
    const d = (p[0] - at[0]) ** 2 + (p[1] - at[1]) ** 2;
    if (d < bestD) [best, bestD] = [p, d];
  }
  return best;
}

/** Place names wait for the page to ask (`wantPlaces`), so they stay off a slow link while the basemap loads. */
let placesWanted: () => void;
const placesGo = new Promise<void>((resolve) => (placesWanted = resolve));
/** The guide (two megabytes, only for pages and search) waits the same way, for `wantGuide`. */
let guideWanted: () => void;
const guideGo = new Promise<void>((resolve) => (guideWanted = resolve));

/** Fetch live alerts if due; when what is shown changes, the guide's info goes out again and pages reload theirs. */
async function liveAlerts() {
  if (await guide.refreshLive()) self.postMessage({ type: 'dataset', info: guide.guideInfo() });
}

self.onmessage = async (e: MessageEvent) => {
  const m = e.data;
  try {
    if (m.type === 'load') {
      let ok = true;
      const run = async (r: Record | undefined, load: (r: Record) => Promise<void>) => {
        if (!r) return;
        try {
          await load(r);
        } catch (err) {
          ok = false;
          self.postMessage({ type: 'error', error: String(err) });
        }
      };
      // DOC first: it is what the map draws, and on a slow link the gazetteer would halve its bandwidth.
      await run(m.doc, loadDoc);
      await Promise.all([
        run(m.places, (r) => placesGo.then(() => loadPlaces(r))),
        run(m.guide, (r) =>
          guideGo
            .then(() => guide.loadGuide(r))
            .then((info) => {
              self.postMessage({ type: 'dataset', info });
              void liveAlerts();
            }),
        ),
      ]);
      if (ok) self.postMessage({ type: 'loaded' });
    } else if (m.type === 'places') {
      placesWanted();
    } else if (m.type === 'guide') {
      guideWanted();
    } else if (m.type === 'live') {
      void liveAlerts();
    } else if (m.type === 'walk') {
      self.postMessage({ type: 'reply', id: m.id, value: walkDetail(m.walkId) });
    } else if (m.type === 'search') {
      self.postMessage({ type: 'reply', id: m.id, value: search(m.q, m.from) });
    } else if (m.type === 'near') {
      self.postMessage({ type: 'reply', id: m.id, value: near(m.at, m.radius, m.limit) });
    } else if (m.type === 'detail') {
      self.postMessage({ type: 'reply', id: m.id, value: detail(m.featureId) });
    }
  } catch (err) {
    if (m.id != null) self.postMessage({ type: 'reply', id: m.id, error: String(err) });
    else self.postMessage({ type: 'error', error: String(err) });
  }
};
