// Where a DOC walk is, and which DOC tracks it shares, whatever shape the guide gives it:
// a Point (the 2026-11-24 guide), or DOC's line (a MultiLineString since 2026-11-26) with a
// `marker`. Self-contained, so `node --test` can load it without the bundler.

export type LngLat = [number, number];
export type Bounds = [number, number, number, number];
type Geometry = { type: string; coordinates: unknown } | null | undefined;

/** The walk's lines, or null for a Point (or nothing). */
export function walkLines(g: Geometry): LngLat[][] | null {
  if (g?.type === 'MultiLineString') {
    const lines = (g.coordinates as LngLat[][]).filter((l) => l.length > 0);
    return lines.length ? lines : null;
  }
  if (g?.type === 'LineString') return (g.coordinates as LngLat[]).length ? [g.coordinates as LngLat[]] : null;
  return null;
}

/** One point for the walk: DOC's marker, else the Point, else the line's first vertex. */
export function walkPoint(marker: unknown, g: Geometry): LngLat | null {
  if (Array.isArray(marker) && marker.length === 2 && marker.every((v) => typeof v === 'number')) return marker as LngLat;
  if (g?.type === 'Point') return g.coordinates as LngLat;
  return walkLines(g)?.[0][0] ?? null;
}

export function boundsOf(lines: LngLat[][]): Bounds {
  const b: Bounds = [180, 90, -180, -90];
  for (const line of lines) for (const [x, y] of line) {
    b[0] = Math.min(b[0], x); b[1] = Math.min(b[1], y); b[2] = Math.max(b[2], x); b[3] = Math.max(b[3], y);
  }
  return b;
}

/** Whether a point, or a box, lies within `m` metres of a box. */
export function nearBox(p: LngLat | Bounds, b: Bounds, m: number) {
  const [x0, y0, x1, y1] = p.length === 2 ? [p[0], p[1], p[0], p[1]] : p;
  const dy = m / 110574, dx = m / (111320 * Math.cos((((y0 + y1) / 2) * Math.PI) / 180));
  return x1 >= b[0] - dx && x0 <= b[2] + dx && y1 >= b[1] - dy && y0 <= b[3] + dy;
}

const KY = 110574;
const kx = (lat: number) => 111320 * Math.cos((lat * Math.PI) / 180);

/** Metres along some lines (flat earth per segment: fine for walks). */
export function lengthOf(lines: LngLat[][]): number {
  let m = 0;
  for (const l of lines) for (let i = 1; i < l.length; i++) m += Math.hypot((l[i][0] - l[i - 1][0]) * kx(l[i][1]), (l[i][1] - l[i - 1][1]) * KY);
  return m;
}

/** Metres from a point to the nearest point of some lines. */
export function toLines(p: LngLat, lines: LngLat[][]): number {
  const k = kx(p[1]);
  let best = Infinity;
  for (const line of lines) {
    if (line.length === 1) best = Math.min(best, Math.hypot((line[0][0] - p[0]) * k, (line[0][1] - p[1]) * KY));
    for (let i = 1; i < line.length; i++) best = Math.min(best, toSegment(p, line[i - 1], line[i], k));
  }
  return best;
}

function toSegment(p: LngLat, a: LngLat, b: LngLat, k: number) {
  const ax = (a[0] - p[0]) * k, ay = (a[1] - p[1]) * KY, bx = (b[0] - p[0]) * k, by = (b[1] - p[1]) * KY;
  const dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
  const t = len ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len)) : 0;
  return Math.hypot(ax + t * dx, ay + t * dy);
}

/** About 500 m: a point's neighbourhood is its own cell and the eight around it. */
const CELL = 0.005;

/** A grid of some lines' segments, for asking how far many points are from them. */
export function segmentIndex(lines: LngLat[][]) {
  const grid = new Map<string, [LngLat, LngLat][]>();
  const add = (key: string, s: [LngLat, LngLat]) => (grid.get(key) ?? grid.set(key, []).get(key)!).push(s);
  for (const l of lines) for (let i = 1; i < l.length; i++) {
    const [a, b] = [l[i - 1], l[i]];
    // Every cell the segment's box touches (segments are short next to a cell).
    for (let x = Math.floor(Math.min(a[0], b[0]) / CELL); x <= Math.floor(Math.max(a[0], b[0]) / CELL); x++)
      for (let y = Math.floor(Math.min(a[1], b[1]) / CELL); y <= Math.floor(Math.max(a[1], b[1]) / CELL); y++) add(`${x},${y}`, [a, b]);
  }
  /** Metres to the nearest segment, or Infinity past roughly one cell. */
  return (p: LngLat) => {
    const cx = Math.floor(p[0] / CELL), cy = Math.floor(p[1] / CELL), k = kx(p[1]);
    let best = Infinity;
    for (let x = cx - 1; x <= cx + 1; x++) for (let y = cy - 1; y <= cy + 1; y++) for (const [a, b] of grid.get(`${x},${y}`) ?? []) best = Math.min(best, toSegment(p, a, b, k));
    return best;
  };
}

/** Metres of `lines` that run within `tolerance` metres of whatever `near` measures, sampled every `step` metres. */
export function sharedLength(lines: LngLat[][], near: (p: LngLat) => number, tolerance = 30, step = 20): number {
  let shared = 0;
  for (const l of lines) {
    let prev: LngLat | null = null, prevIn = false;
    for (let i = 0; i < l.length; i++) {
      // The segment from the previous vertex, cut into pieces no longer than `step`.
      const pts: LngLat[] = [];
      if (i === 0) pts.push(l[0]);
      else {
        const [a, b] = [l[i - 1], l[i]];
        const n = Math.max(1, Math.ceil(Math.hypot((b[0] - a[0]) * kx(b[1]), (b[1] - a[1]) * KY) / step));
        for (let j = 1; j <= n; j++) pts.push([a[0] + ((b[0] - a[0]) * j) / n, a[1] + ((b[1] - a[1]) * j) / n]);
      }
      for (const p of pts) {
        const inside = near(p) <= tolerance;
        if (prev && inside && prevIn) shared += Math.hypot((p[0] - prev[0]) * kx(p[1]), (p[1] - prev[1]) * KY);
        prev = p;
        prevIn = inside;
      }
    }
  }
  return shared;
}

/**
 * Whether a walk and a track share a good stretch: at least 300 m of the track within 30 m of
 * the walk, or half the shorter of the two when that is less (a short walk on a long track).
 */
export function sharesStretch(track: LngLat[][], walk: LngLat[][], walkNear = segmentIndex(walk)): number {
  const shared = sharedLength(track, walkNear);
  const need = Math.min(300, 0.5 * Math.min(lengthOf(track), lengthOf(walk)));
  return shared >= need && shared > 0 ? shared : 0;
}
