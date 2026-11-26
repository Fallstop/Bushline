// The DOC guide inside the data worker: loaded after DOC, joined to DOC's huts and
// campsites by feature ID, and its walks indexed for search, walk pages and track pages.
// Walks may be Points (the 2026-11-24 guide) or DOC's lines with a marker (2026-11-26).

import { dataset, datasetFile, type Record } from './api';
import { distance, fold, fromHere, type LngLat } from './geo';
import { difficulty, type Alerts, type GuideAlert, type GuidePlace, type GuideWalk } from './guide';
import type { DatasetInfo, SearchHit } from './types';
import { boundsOf, nearBox, segmentIndex, sharesStretch, toLines, walkLines, walkPoint, type Bounds } from './walkGeometry';

export interface Walk {
  id: string;
  walk: GuideWalk;
  /** DOC's pin, else the Point, else the line's first vertex. */
  at: LngLat;
  lines: LngLat[][] | null;
  bounds: Bounds | null;
  folded: string;
  /** Built on first use: the line's segments in a grid. */
  near?: (p: LngLat) => number;
}

export const places = new Map<string, GuidePlace>();
export const alerts = new Map<string, Alerts>();
export const walks = new Map<string, Walk>();

type Fc<P> = { features: { id: string; geometry: { type: string; coordinates: unknown } | null; properties: P }[] };

export async function loadGuide(r: Record): Promise<DatasetInfo> {
  const d = await dataset(r);
  const read = <P,>(id: string) => {
    const f = d.files.find((x) => x.id === id);
    return f ? datasetFile<Fc<P>>(f) : Promise.resolve({ features: [] } as Fc<P>);
  };
  const [huts, campsites, alertFc, walkFc] = await Promise.all([
    read<GuidePlace>('huts'),
    read<GuidePlace>('campsites'),
    read<{ alerts: GuideAlert[]; fetchedAt?: string }>('alerts'),
    read<GuideWalk>('walks'),
  ]);
  for (const f of [...huts.features, ...campsites.features]) places.set(f.id, f.properties);
  let newest: string | undefined;
  for (const f of alertFc.features) {
    const { alerts: list, fetchedAt } = f.properties;
    alerts.set(f.id, { alerts: list, fetchedAt });
    if (fetchedAt && (!newest || fetchedAt > newest)) newest = fetchedAt;
  }
  for (const f of walkFc.features) {
    const at = walkPoint(f.properties.marker, f.geometry);
    if (!at) continue;
    const lines = walkLines(f.geometry);
    walks.set(f.id, { id: f.id, walk: f.properties, at, lines, bounds: lines && boundsOf(lines), folded: fold(f.properties.name ?? '') });
  }
  // The descriptor's `doc-alerts` source names the newest fetch; the features say it too.
  const source = (d.sources as { id: string; acquiredAt?: string }[]).find((s) => s.id === 'doc-alerts');
  return { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution, alertsAt: source?.acquiredAt ?? newest };
}

const nearWalk = (w: Walk) => (w.near ??= segmentIndex(w.lines ?? []));

export const walkHit = (w: Walk, from: LngLat): SearchHit => ({
  kind: 'walk',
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
    if (w.lines && w.bounds) {
      if (!nearBox(w.bounds, bounds, 30)) continue;
      const shared = sharesStretch(lines, w.lines, nearWalk(w));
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
 * DOC tracks for a walk page, given every track's lines and bounds: those the walk's line runs
 * along (most shared first), or for a walk with only a point, those within 300 m of it.
 */
export function tracksOf<T extends { lines: LngLat[][]; bounds: Bounds }>(w: Walk, tracks: Iterable<T>): T[] {
  const found: { t: T; rank: number }[] = [];
  for (const t of tracks) {
    if (w.lines && w.bounds) {
      if (!nearBox(t.bounds, w.bounds, 30)) continue;
      const shared = sharesStretch(t.lines, w.lines, nearWalk(w));
      if (shared) found.push({ t, rank: -shared });
    } else if (nearBox(w.at, t.bounds, 300)) {
      const d = toLines(w.at, t.lines);
      if (d < 300) found.push({ t, rank: d });
    }
  }
  return found.sort((a, b) => a.rank - b.rank).slice(0, 8).map((x) => x.t);
}

export function searchWalks(term: string, from: LngLat) {
  return [...walks.values()].filter((w) => w.folded.includes(term)).map((w) => ({ hit: walkHit(w, from), d: distance(from, w.at) }));
}
