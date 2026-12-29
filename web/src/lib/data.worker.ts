/// <reference lib="webworker" />
// Loads the DOC, DOC guide and place-name datasets off the main thread:
// verifies and parses them, cuts the visible DOC tiles, and answers
// searches and detail lookups from the full records.

import { dataset, datasetBody, type Record } from './api';
import { distance, fold, fromHere, type LngLat } from './geo';
import type { WalkDetail } from './guide';
import * as guide from './guideIndex';
import { closestNames, entry, findPlaces, type Entry, type Feature } from './gazetteer';
import { readFeatures } from './features';
import { featureOf, listed, linesOf, type Listed } from './docIndex';
import { expandLines } from './lineBuffer';
import { DocTiles } from './docTiles';
import { LineStops, packLines } from './lineStops';
import { nearBox } from './walkGeometry';
import type { DatasetInfo, DocDetail, DocFeature, DocKind, SearchHit } from './types';

declare const self: DedicatedWorkerGlobalScope;

const docs = new Map<string, Listed>();
let places: Entry[] = [];
let stops: LineStops<SearchHit> | undefined;

function lineStops(packed: Float64Array) {
  if (!stops) {
    const list: SearchHit[] = [];
    for (const f of docs.values()) if (f.properties.kind !== 'tracks') {
      list.push({ kind: KIND_LABEL[f.properties.kind], id: f.id, name: f.properties.name, at: f.at, detail: '' });
    }
    stops = new LineStops(list);
  }
  // The geometry index outlives live alert updates. Annotate only the
  // returned sites, without copying guide content across the worker boundary.
  return stops.along(packed).map(stop => {
    const alertCount = guide.alertsFor(stop.place.id)?.alerts.length;
    return alertCount ? { ...stop, place: { ...stop.place, alertCount } } : stop;
  });
}

const KIND_LABEL = { tracks: 'track', huts: 'hut', campsites: 'campsite' } as const;

function hit(f: Listed, from: LngLat): SearchHit {
  const kind = KIND_LABEL[f.properties.kind];
  return { kind, id: f.id, alertCount: guide.alertsFor(f.id)?.alerts.length, name: f.properties.name, detail: fromHere(from, f.at), at: f.at, bounds: kind === 'track' ? f.bounds : undefined };
}

function lengthOf(parts: LngLat[][]) {
  let m = 0;
  for (const line of parts) for (let i = 1; i < line.length; i++) m += distance(line[i - 1], line[i]);
  return m;
}

// Keep verified layers across partial retries. A hidden overlay needs no projected grid.
const layers = new Map<DocKind, Listed[] | DocTiles>();
function tile(kind: DocKind, z: number, x: number, y: number) {
  let layer = layers.get(kind);
  if (!layer) throw Error('Missing DOC layer');
  if (!(layer instanceof DocTiles)) {
    layer = new DocTiles(kind, layer);
    layers.set(kind, layer);
  }
  return layer.tile(z,x,y);
}

async function loadDoc(r: Record) {
  const d = await dataset(r);
  const info: DatasetInfo = { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution };
  const kinds: DocKind[] = ['huts', 'campsites', 'tracks'];
  const parts = await Promise.allSettled(
    kinds.map(async (kind) => {
      if (layers.has(kind)) return;
      const file = d.files.find((f) => f.id === kind);
      if (!file) return;
      const rows = await readFeatures<DocFeature, Listed>(await datasetBody(file), file.features, f => listed(f,kind));
      if (kind !== 'tracks') stops = undefined;
      for (const f of rows) docs.set(f.id,f);
      layers.set(kind,rows);
      self.postMessage({ type: 'layer', kind });
    }),
  );
  for (const part of parts) if (part.status === 'rejected') throw part.reason;
  self.postMessage({ type: 'dataset', info });
}

async function loadPlaces(r: Record) {
  const d = await dataset(r);
  const file = d.files[0];
  places = await readFeatures<Feature,Entry>(await datasetBody(file),file.features,entry);
  self.postMessage({ type: 'dataset', info: { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution } satisfies DatasetInfo });
}

function search(q: string, from: LngLat, pointsOnly: boolean, docId?: string): { doc: SearchHit[]; places: SearchHit[] } {
  if (docId) {
    const f = docs.get(docId) ?? guide.walks.get(docId);
    return { doc: !f ? [] : ['walk' in f ? guide.walkHit(f, from) : hit(f, from)], places: [] };
  }
  const term = fold(q.trim());
  if (term.length < 2) return { doc: [], places: [] };
  const matched = pointsOnly
    ? closestNames([docs.values()],term,from, (f) => f.properties.kind !== 'tracks')
    : closestNames<Listed | guide.Walk>([docs.values(),guide.walks.values()],term,from);
  const doc = matched.map(f => 'walk' in f ? guide.walkHit(f,from) : hit(f,from));
  return { doc, places: findPlaces(places, term, from) };
}

function detail(id: string): DocDetail | null {
  const f = docs.get(id);
  if (!f) return null;
  const isTrack = f.properties.kind === 'tracks';
  const nearby = isTrack ? [] : hutsNear(f.at, id);
  const parts = linesOf(f);
  return {
    feature: featureOf(f, parts),
    bounds: f.bounds,
    lengthMetres: isTrack ? lengthOf(parts) : undefined,
    nearby,
    stops: isTrack ? lineStops(packLines(parts)) : undefined,
    guide: guide.places.get(id),
    alerts: guide.alertsFor(id),
    walks: isTrack ? guide.walksOn(parts, f.bounds) : undefined,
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
  const tracks = guide.tracksOf(w, docs.values()).map(f => ({ ...hit(f, w.at), detail: 'DOC track' }));
  const parts = w.line ? expandLines(w.line) : undefined;
  const stops = parts ? lineStops(packLines(parts)) : undefined;
  return { id, walk: w.walk, at: w.at, lines: parts, bounds: w.bounds ?? undefined, tracks, stops,
    nearby: stops?.length ? [] : hutsNear(w.at), alerts: guide.alertsFor(id) };
}

/** DOC huts, campsites and tracks within `radius` metres of a point, nearest first. */
function near(at: LngLat, radius: number, limit: number): SearchHit[] {
  const matches: { d: number; at: LngLat; f: Listed }[] = [];
  for (const f of docs.values()) {
    if (!nearBox(at, f.bounds, radius*1.02)) continue;
    const nearest = f.properties.kind === 'tracks' ? nearestOnLines(f, at) : f.at;
    const d = distance(at, nearest);
    if (d < radius) matches.push({ f, d, at: nearest });
  }
  return matches.sort((a,b) => a.d-b.d).slice(0,limit)
    .map(({ f, at: nearest }) => ({ ...hit(f,at), detail: fromHere(at,nearest) }));
}

/** The vertex of a track nearest a point (a few metres off a true projection is fine for "nearby"). */
function nearestOnLines(f: Listed, at: LngLat): LngLat {
  let best = f.at, bestD = Infinity;
  const longitudeScale = Math.cos(at[1]*Math.PI/180);
  for (const line of linesOf(f)) for (const p of line) {
    const d = ((p[0] - at[0])*longitudeScale) ** 2 + (p[1] - at[1]) ** 2;
    if (d < bestD) [best, bestD] = [p, d];
  }
  return best;
}

/** Place names wait for the page to ask (`wantPlaces`), so they stay off a slow link while the basemap loads. */
let placesWanted: () => void;
const placesGo = new Promise<void>((resolve) => (placesWanted = resolve));
/** The guide (three megabytes, only for pages and search) waits the same way, for `wantGuide`. */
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
      const run = async (r: Record | undefined, load: (r: Record) => Promise<void>) => {
        if (!r) return;
        try {
          await load(r);
        } catch (err) {
          self.postMessage({ type: 'error', dataset: r.id, error: String(err) });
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
    } else if (m.type === 'tile') {
      const value = tile(m.kind,m.z,m.x,m.y);
      self.postMessage({ type: 'reply', id: m.id, value }, [value]);
    } else if (m.type === 'places') {
      placesWanted();
    } else if (m.type === 'guide') {
      guideWanted();
    } else if (m.type === 'live') {
      void liveAlerts();
    } else if (m.type === 'reference') {
      const w = guide.walks.get(m.walkId);
      const value = w ? {
        hit: { id: w.id, kind: 'walk', name: w.walk.name, at: w.at, bounds: w.bounds ?? undefined, detail: 'DOC walk' },
        time: w.walk.time, url: w.walk.url, alerts: guide.alertsFor(w.id),
      } : null;
      self.postMessage({ type: 'reply', id: m.id, value });
    } else if (m.type === 'walk') {
      self.postMessage({ type: 'reply', id: m.id, value: walkDetail(m.walkId) });
    } else if (m.type === 'search') {
      self.postMessage({ type: 'reply', id: m.id, value: search(m.q, m.from, m.pointsOnly, m.docId) });
    } else if (m.type === 'stops') {
      self.postMessage({ type: 'reply', id: m.id, value: lineStops(m.packed) });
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
