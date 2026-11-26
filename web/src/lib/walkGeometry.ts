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

const toSegment = (p: LngLat, a: LngLat, b: LngLat, k: number) => toSegmentAt(p, a, b, k)[0];

/** About 500 m: a point's neighbourhood is its own cell and the eight around it. */
const CELL = 0.005;

type Segment = { a: LngLat; b: LngLat; from: number; len: number };
/** Where a point meets some lines: metres away, and metres along them to there. */
export type Fix = { d: number; along: number };

/**
 * A grid of some lines' segments, for asking how far many points are from them and how far
 * along the lines the nearest point is (the lines in their given order, end to end).
 */
export function chainageIndex(lines: LngLat[][]): (p: LngLat) => Fix {
  const grid = new Map<string, Segment[]>();
  let from = 0;
  for (const l of lines) for (let i = 1; i < l.length; i++) {
    const [a, b] = [l[i - 1], l[i]];
    const seg = { a, b, from, len: Math.hypot((b[0] - a[0]) * kx(b[1]), (b[1] - a[1]) * KY) };
    from += seg.len;
    // Every cell the segment's box touches (segments are short next to a cell).
    for (let x = Math.floor(Math.min(a[0], b[0]) / CELL); x <= Math.floor(Math.max(a[0], b[0]) / CELL); x++)
      for (let y = Math.floor(Math.min(a[1], b[1]) / CELL); y <= Math.floor(Math.max(a[1], b[1]) / CELL); y++) {
        const key = `${x},${y}`;
        (grid.get(key) ?? grid.set(key, []).get(key)!).push(seg);
      }
  }
  /** Infinity past roughly one cell. */
  return (p) => {
    const cx = Math.floor(p[0] / CELL), cy = Math.floor(p[1] / CELL), k = kx(p[1]);
    const best: Fix = { d: Infinity, along: 0 };
    for (let x = cx - 1; x <= cx + 1; x++)
      for (let y = cy - 1; y <= cy + 1; y++)
        for (const s of grid.get(`${x},${y}`) ?? []) {
          const [d, t] = toSegmentAt(p, s.a, s.b, k);
          if (d < best.d) [best.d, best.along] = [d, s.from + t * s.len];
        }
    return best;
  };
}

/** Metres to the nearest segment of some lines, or Infinity past roughly one cell. */
export function segmentIndex(lines: LngLat[][]): (p: LngLat) => number {
  const at = chainageIndex(lines);
  return (p) => at(p).d;
}

function toSegmentAt(p: LngLat, a: LngLat, b: LngLat, k: number): [number, number] {
  const ax = (a[0] - p[0]) * k, ay = (a[1] - p[1]) * KY, bx = (b[0] - p[0]) * k, by = (b[1] - p[1]) * KY;
  const dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
  const t = len ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len)) : 0;
  return [Math.hypot(ax + t * dx, ay + t * dy), t];
}

/** Points every `step` metres or less along some lines, each with the distance from the one before (0 at a line's start). */
function eachSample(lines: LngLat[][], step: number, visit: (p: LngLat, gap: number) => void) {
  for (const l of lines) {
    if (l.length) visit(l[0], 0);
    for (let i = 1; i < l.length; i++) {
      const [a, b] = [l[i - 1], l[i]];
      const len = Math.hypot((b[0] - a[0]) * kx(b[1]), (b[1] - a[1]) * KY);
      const n = Math.max(1, Math.ceil(len / step));
      for (let j = 1; j <= n; j++) visit([a[0] + ((b[0] - a[0]) * j) / n, a[1] + ((b[1] - a[1]) * j) / n], len / n);
    }
  }
}

/** Metres of `lines` that run within `tolerance` metres of whatever `near` measures, sampled every `step` metres. */
export function sharedLength(lines: LngLat[][], near: (p: LngLat) => number, tolerance = 30, step = 20): number {
  let shared = 0, prevIn = false;
  eachSample(lines, step, (p, gap) => {
    const inside = near(p) <= tolerance;
    if (gap && inside && prevIn) shared += gap;
    prevIn = inside;
  });
  return shared;
}

const metres = (a: LngLat, b: LngLat) => Math.hypot((a[0] - b[0]) * kx(a[1]), (a[1] - b[1]) * KY);

/**
 * The walk's main line, end to end: DOC stores a walk as parts in no set order, some of them
 * side trips or short connectors. Parts whose ends meet (within 50 m) are joined, the longest
 * chain of them is the main line, and it runs from the end nearer DOC's pin (often the start).
 */
export function mainLine(lines: LngLat[][], marker?: LngLat | null): LngLat[] {
  const parts = lines.filter((l) => l.length > 1);
  if (parts.length === 0) return lines[0] ?? [];
  // Ends within 50 m of each other are one node.
  const ends: LngLat[] = [];
  const node = (p: LngLat) => {
    const i = ends.findIndex((e) => metres(e, p) < 50);
    return i >= 0 ? i : ends.push(p) - 1;
  };
  const edges = parts.map((l) => ({ l, a: node(l[0]), b: node(l[l.length - 1]), len: lengthOf([l]) }));
  let best: { len: number; path: { l: LngLat[]; reversed: boolean }[] } = { len: -1, path: [] };
  let budget = 50000; // a loop-rich walk settles for the best chain found so far
  const walk = (at: number, used: Set<number>, len: number, path: { l: LngLat[]; reversed: boolean }[]) => {
    if (len > best.len) best = { len, path: [...path] };
    edges.forEach((e, i) => {
      if (used.has(i) || budget-- <= 0 || (e.a !== at && e.b !== at)) return;
      used.add(i);
      path.push({ l: e.l, reversed: e.a !== at });
      walk(e.a === at ? e.b : e.a, used, len + e.len, path);
      path.pop();
      used.delete(i);
    });
  };
  for (let n = 0; n < ends.length; n++) walk(n, new Set(), 0, []);
  const line = best.path.flatMap(({ l, reversed }, k) => (reversed ? [...l].reverse() : l).slice(k ? 1 : 0));
  if (!line.length) return parts[0]; // every part of zero length
  return marker && metres(line[line.length - 1], marker) < metres(line[0], marker) ? line.reverse() : line;
}

/**
 * Every part of a walk in the order someone walking it from `start` would meet them: from
 * `start`, each next part is the one with an end nearest the last one's far end. Spurs and side
 * trips fall in where they leave; gaps between parts count as straight steps.
 */
export function walkOrder(lines: LngLat[][], start: LngLat): LngLat[] {
  const left = lines.filter((l) => l.length > 0);
  const out: LngLat[] = [];
  let at = start;
  while (left.length) {
    let best = 0, flip = false, d = Infinity;
    left.forEach((l, i) => {
      const [a, b] = [metres(at, l[0]), metres(at, l[l.length - 1])];
      if (Math.min(a, b) < d) [d, best, flip] = [Math.min(a, b), i, b < a];
    });
    const [l] = left.splice(best, 1);
    out.push(...(flip ? [...l].reverse() : l));
    at = out[out.length - 1];
  }
  return out;
}

/** What `pieceOfWalk` needs to know about a walk, built once per walk. */
export interface WalkIndex {
  /** Metres to the nearest of the walk's lines. */
  near: (p: LngLat) => number;
  /** Metres to the main line, or Infinity. */
  nearMain: (p: LngLat) => number;
  /** Where a point meets the walk in walking order (`walkOrder`). */
  orderAt: (p: LngLat) => Fix;
}

/**
 * Where a walk starts, for ordering: of the two part ends farthest apart (its two extremes),
 * the one nearer DOC's pin, which is often at or near the start.
 */
export function walkStart(lines: LngLat[][], marker?: LngLat | null): LngLat {
  const ends = lines.filter((l) => l.length).flatMap((l) => [l[0], l[l.length - 1]]);
  let [a, b, d] = [ends[0], ends[0], -1];
  for (let i = 0; i < ends.length; i++) for (let j = i + 1; j < ends.length; j++) {
    const m = metres(ends[i], ends[j]);
    if (m > d) [a, b, d] = [ends[i], ends[j], m];
  }
  return marker && a && metres(b, marker) < metres(a, marker) ? b : (a ?? [0, 0]);
}

export function walkIndex(lines: LngLat[][], marker?: LngLat | null): WalkIndex {
  const main = mainLine(lines, marker);
  const orderAt = chainageIndex([walkOrder(lines, walkStart(lines, marker))]);
  return { near: segmentIndex(lines), nearMain: segmentIndex([main]), orderAt };
}

/**
 * A DOC track as a piece of a walk: how much of it lies on the walk's lines, and how far into
 * the walk (in walking order) it starts. Null for a piece that only touches, crosses or spurs
 * off the walk: it needs 150 m on the walk, or, if shorter than 300 m, to lie almost wholly on
 * the walk's main line.
 */
export function pieceOfWalk(track: LngLat[][], walk: WalkIndex, tolerance = 30): { shared: number; along: number } | null {
  let shared = 0, onMain = 0, along = Infinity, prevIn = false, prevMain = false;
  eachSample(track, 20, (p, gap) => {
    const o = walk.orderAt(p);
    const inside = o.d <= tolerance;
    const main = walk.nearMain(p) <= tolerance;
    if (inside) along = Math.min(along, o.along);
    if (gap && inside && prevIn) shared += gap;
    if (gap && main && prevMain) onMain += gap;
    [prevIn, prevMain] = [inside, main];
  });
  const len = lengthOf(track);
  return shared >= 150 || (len < 300 && onMain > 0 && onMain >= 0.8 * len) ? { shared, along } : null;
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
