// The DOC guide inside the data worker: loaded after DOC, joined to DOC's huts and
// campsites by feature ID, and its walks indexed for search and for track pages.

import { dataset, datasetFile, type Record } from './api';
import { distance, fold, fromHere, type LngLat } from './geo';
import { difficulty, type GuideAlert, type GuidePlace, type GuideWalk } from './guide';
import type { DatasetInfo, SearchHit } from './types';

export interface Walk { id: string; walk: GuideWalk; at: LngLat; folded: string }

export const places = new Map<string, GuidePlace>();
export const alerts = new Map<string, GuideAlert[]>();
export const walks = new Map<string, Walk>();

type Fc<P> = { features: { id: string; geometry: { type: string; coordinates: unknown } | null; properties: P }[] };

export async function loadGuide(r: Record): Promise<DatasetInfo> {
  const d = await dataset(r);
  const file = (id: string) => d.files.find((f) => f.id === id);
  const read = <P,>(id: string) => {
    const f = file(id);
    return f ? datasetFile<Fc<P>>(f) : Promise.resolve({ features: [] } as Fc<P>);
  };
  const [huts, campsites, alertFc, walkFc] = await Promise.all([
    read<GuidePlace>('huts'),
    read<GuidePlace>('campsites'),
    read<{ alerts: GuideAlert[] }>('alerts'),
    read<GuideWalk>('walks'),
  ]);
  for (const f of [...huts.features, ...campsites.features]) places.set(f.id, f.properties);
  for (const f of alertFc.features) alerts.set(f.id, f.properties.alerts);
  for (const f of walkFc.features) {
    const g = f.geometry;
    // DOC's layer gives a point; a line would be placed at its first vertex.
    const at = (g?.type === 'Point' ? g.coordinates : g?.type === 'LineString' ? (g.coordinates as LngLat[])[0] : null) as LngLat | null;
    if (at) walks.set(f.id, { id: f.id, walk: f.properties, at, folded: fold(f.properties.name ?? '') });
  }
  return { id: d.id, name: d.name, snapshotDate: d.snapshotDate, attribution: d.attribution };
}

export const walkHit = (w: Walk, from: LngLat): SearchHit => ({ kind: 'walk', id: w.id, name: w.walk.name, detail: fromHere(from, w.at), at: w.at });

/** Metres from a point to the nearest point of some lines (flat-earth: fine within a few kilometres). */
export function toLines(p: LngLat, lines: LngLat[][]): number {
  const kx = 111320 * Math.cos((p[1] * Math.PI) / 180), ky = 110574;
  let best = Infinity;
  const at = (q: LngLat) => [(q[0] - p[0]) * kx, (q[1] - p[1]) * ky];
  for (const line of lines) {
    if (line.length === 1) best = Math.min(best, Math.hypot(...(at(line[0]) as [number, number])));
    for (let i = 1; i < line.length; i++) {
      const [ax, ay] = at(line[i - 1]), [bx, by] = at(line[i]);
      const dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
      const t = len ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len)) : 0;
      best = Math.min(best, Math.hypot(ax + t * dx, ay + t * dy));
    }
  }
  return best;
}

/** Whether a point lies within `m` metres of a bounding box (a cheap test before `toLines`). */
export function nearBox(p: LngLat, b: [number, number, number, number], m: number) {
  const dy = m / 110574, dx = m / (111320 * Math.cos((p[1] * Math.PI) / 180));
  return p[0] >= b[0] - dx && p[0] <= b[2] + dx && p[1] >= b[1] - dy && p[1] <= b[3] + dy;
}

/** Walks whose point lies within `m` metres of a track's lines, nearest first. */
export function walksOn(lines: LngLat[][], bounds: [number, number, number, number], m = 150): SearchHit[] {
  return [...walks.values()]
    .filter((w) => nearBox(w.at, bounds, m))
    .map((w) => ({ w, d: toLines(w.at, lines) }))
    .filter((x) => x.d < m)
    .sort((a, b) => a.d - b.d)
    .slice(0, 8)
    .map(({ w }) => ({ ...walkHit(w, w.at), detail: [difficulty(w.walk), w.walk.time].filter(Boolean).join(' · ') }));
}

export function searchWalks(term: string, from: LngLat) {
  return [...walks.values()].filter((w) => w.folded.includes(term)).map((w) => ({ hit: walkHit(w, from), d: distance(from, w.at) }));
}
