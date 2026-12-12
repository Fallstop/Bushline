// The DOC guide inside the data worker: loaded after DOC, joined to DOC's huts and
// campsites by feature ID, and its walks indexed for search, walk pages and track pages.
// Walks may be Points (the 2026-11-24 guide) or DOC's lines with a marker (2026-11-26).

import type { Listed } from './docIndex';
import { expandLines, storeLines, type LineBuffer } from './lineBuffer';
import { readFeatures } from './features';
import { dataset, datasetBody, datasetFile, type Record } from './api';
import { fold, fromHere, type LngLat } from './geo';
import { difficulty, type Alerts, type GuideAlert, type GuidePlace, type GuideWalk } from './guide';
import { choose, cleanAlerts, LIVE_ALERTS_URL, LiveAlerts, type AlertSet } from './liveAlerts';
import type { DatasetInfo, SearchHit } from './types';
import { boundsOf, nearBox, pieceOfWalk, sharesStretch, toLines, walkIndex, walkLines, walkPoint, type Bounds, type WalkIndex } from './walkGeometry';

export interface Walk {
  id: string;
  walk: GuideWalk;
  /** DOC's pin, else the Point, else the line's first vertex. */
  at: LngLat;
  line: LineBuffer | null;
  bounds: Bounds | null;
  folded: string;
  /** Built on first use (see walkIndex). */
  index?: WalkIndex;
}

export const places = new Map<string, GuidePlace>();
/** The release's alerts: the baseline whenever no newer live copy is in hand. */
let releaseAlerts: AlertSet = { byId: new Map<string, Alerts>() };
let info: DatasetInfo | null = null;
export const walks = new Map<string, Walk>();

type Fc<P> = { features: { id: string; geometry: { type: string; coordinates: unknown } | null; properties: P }[] };

export async function loadGuide(r: Record): Promise<DatasetInfo> {
  const d = await dataset(r);
  const read = <P,>(id: string) => {
    const f = d.files.find((x) => x.id === id);
    return f ? datasetFile<Fc<P>>(f) : Promise.resolve({ features: [] } as Fc<P>);
  };
  const readWalks = async () => {
    const file = d.files.find(f => f.id === 'walks');
    if (!file) return [];
    return readFeatures<Fc<GuideWalk>['features'][number], Walk | null>(await datasetBody(file),file.features,f => {
      const at = walkPoint(f.properties.marker,f.geometry);
      if (!at) return null;
      const lines = walkLines(f.geometry);
      return { id:f.id, walk:f.properties, at, line:lines && storeLines(lines),
        bounds:lines && boundsOf(lines), folded:fold(f.properties.name ?? '') };
    });
  };
  const [huts, campsites, alertFc, indexed] = await Promise.all([
    read<GuidePlace>('huts'),
    read<GuidePlace>('campsites'),
    read<{ alerts: GuideAlert[]; fetchedAt?: string }>('alerts'),
    readWalks(),
  ]);
  for (const f of [...huts.features, ...campsites.features]) places.set(f.id, f.properties);
  let newest: string | undefined;
  const byId = new Map<string, Alerts>();
  for (const f of alertFc.features) {
    const { alerts: list, fetchedAt } = f.properties;
    const clean = cleanAlerts(list);
    if (clean.length) byId.set(f.id, { alerts: clean, fetchedAt });
    if (fetchedAt && (!newest || fetchedAt > newest)) newest = fetchedAt;
  }
  for (const walk of indexed) if (walk) walks.set(walk.id, walk);
  // The descriptor's `doc-alerts` source names the newest fetch; the features say it too; a
  // guide from before either (2026-11-24) has only its snapshot date.
  const source = (d.sources as { id: string; acquiredAt?: string }[]).find((s) => s.id === 'doc-alerts');
  const checkedAt = source?.acquiredAt ?? newest ?? `${d.snapshotDate}T00:00:00Z`;
  // A page's alerts are as old as the set's check unless the feature says otherwise, so pages
  // with and without alerts agree.
  for (const a of byId.values()) a.fetchedAt ??= checkedAt;
  releaseAlerts = { checkedAt, byId };
  info = { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution };
  await restoreLive();
  return guideInfo()!;
}

// ---- live alerts (the live-alerts contract) ----

const KEPT = 'bushline-live-alerts';
const live = new LiveAlerts(fetch.bind(globalThis), Date.now, (text, etag) => {
  if (typeof caches === 'undefined') return; // not on an insecure origin
  void caches
    .open(KEPT)
    .then((c) => c.put(LIVE_ALERTS_URL, new Response(text, { headers: { 'Content-Type': 'application/json', 'X-ETag': etag ?? '' } })))
    .catch(() => {});
});

/** The copy kept by an earlier visit, so a cold start offline still has the last live alerts. */
async function restoreLive() {
  try {
    if (typeof caches === 'undefined') return;
    const kept = await caches.open(KEPT).then((c) => c.match(LIVE_ALERTS_URL));
    if (kept) live.restore(await kept.json(), kept.headers.get('X-ETag') || null);
  } catch {
    // Nothing kept, or no Cache Storage here: the release's alerts stand.
  }
}

const shown = () => choose(releaseAlerts, live.copy);

/** A hut, campsite or walk's current alerts, from whichever copy was checked last. */
export const alertsFor = (id: string) => shown().byId.get(id);

/** The guide's dataset info, its `alertsAt` saying when the alerts shown were checked. */
export const guideInfo = (): DatasetInfo | null => info && { ...info, alertsAt: shown().checkedAt, alertsAttribution: shown().attribution };

/** Ask for live alerts (rate-limited); true when what is shown changed. Before the guide has loaded, nothing to do. */
export async function refreshLive(): Promise<boolean> {
  if (!info) return false;
  return live.refresh();
}

const indexOf = (w: Walk, lines?: LngLat[][]) => (w.index ??= walkIndex(lines ?? (w.line ? expandLines(w.line) : []), w.walk.marker));

export const walkHit = (w: Walk, from: LngLat): SearchHit => ({
  kind: 'walk',
  alertCount: alertsFor(w.id)?.alerts.length,
  id: w.id,
  name: w.walk.name,
  detail: fromHere(from, w.at),
  at: w.at,
  bounds: w.bounds ?? undefined,
});

const gradeAndTime = (w: Walk) => [difficulty(w.walk), w.walk.time].filter(Boolean).join(' · ');

/**
 * Walks on a track: those whose line shares a good stretch of it, most shared first, then
 * walks with only a point that lies within 150 m of it, nearest first.
 */
export function walksOn(lines: LngLat[][], bounds: Bounds): SearchHit[] {
  const byLine: { w: Walk; shared: number }[] = [];
  const byPoint: { w: Walk; d: number }[] = [];
  for (const w of walks.values()) {
    if (w.line && w.bounds) {
      if (!nearBox(w.bounds, bounds, 30)) continue;
      const parts = expandLines(w.line);
      const shared = sharesStretch(lines, parts, indexOf(w,parts).near);
      if (shared) byLine.push({ w, shared });
    } else if (nearBox(w.at, bounds, 150)) {
      const d = toLines(w.at, lines);
      if (d < 150) byPoint.push({ w, d });
    }
  }
  return [...byLine.sort((a, b) => b.shared - a.shared), ...byPoint.sort((a, b) => a.d - b.d)]
    .slice(0, 8)
    .map(({ w }) => ({ ...walkHit(w, w.at), detail: gradeAndTime(w) }));
}

/**
 * DOC tracks for a walk page, given every track's lines and bounds: the pieces of the walk's
 * line in order along it (tiny spurs left out), or for a walk with only a point, the tracks
 * within 300 m of it, nearest first.
 */
export function tracksOf(w: Walk, tracks: Iterable<Listed>): Listed[] {
  const found: { t: Listed; rank: number }[] = [];
  for (const t of tracks) {
    if (!t.line) continue;
    if (w.line && w.bounds) {
      if (!nearBox(t.bounds, w.bounds, 30)) continue;
      const piece = pieceOfWalk(expandLines(t.line), indexOf(w));
      if (piece) found.push({ t, rank: piece.along });
    } else if (nearBox(w.at, t.bounds, 300)) {
      const d = toLines(w.at, expandLines(t.line));
      if (d < 300) found.push({ t, rank: d });
    }
  }
  return found.sort((a, b) => a.rank - b.rank).map((x) => x.t);
}
