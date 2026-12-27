import { Reader, Writer } from './bytes.ts';
import { distance, type EN } from './geo.ts';

const VERSION = 1, HAS_HEIGHTS = 1, IS_LOOP = 2;
const MOST_BYTES = 4096, MOST_POINTS = 900, MOST_LISTED = 24;
const SIMPLIFY_M = 5, COARSER = 1.25, COARSEST_M = 1000;
const HYSTERESIS_M = 4;
const MOST_U16 = 65535;

/** How many heights a route carries, when it has any: `Heights.profile` of its line. */
export const HEIGHTS = 128;
/** `Stop.kind` at the end, and of a place a GPX file names; the others are the map's label kinds. */
export const FINISH = 15;
export const WAYPOINT = 14;
/** `Mark.kind`. */
export const MARK = { closed: 1, noTrack: 2 } as const;

/** `id` is the place's id, or 0. Distances along a route are metres of its true length, which here is along `points`. */
export interface Stop { along: number; kind: number; id: number; name: string }
export interface Mark { from: number; to: number; kind: number }
export interface Route {
  name: string;
  metres: number;
  climb: number;
  descent: number;
  minutes: number;
  loop: boolean;
  points: EN[];
  /** Evenly spaced along the true length: HEIGHTS of them, or none. */
  heights: number[];
  stops: Stop[];
  marks: Mark[];
}

/** The blob in docs/formats.md, with every point as given. */
export function encode(route: Route): Uint8Array {
  const bytes = write(route);
  if (!bytes) throw new Error('This route is too long for the watch. Add it in parts');
  return bytes;
}

/** The blob for a line at full detail, simplified to 5 m, or as much more as it takes to fit up to `coarsest`, with marks joined to fit. */
export function encodeSimplified(route: Route, coarsest = COARSEST_M): Uint8Array {
  const worth = worths(route.points, SIMPLIFY_M), marks = fewer(route.marks), whole = alongs(route.points, route.metres);
  for (let tolerance = SIMPLIFY_M; tolerance <= coarsest; tolerance *= COARSER) {
    const kept = (_: unknown, i: number) => worth[i] > tolerance;
    const bytes = write({ ...route, points: route.points.filter(kept), marks }, whole.filter(kept));
    if (bytes) return bytes;
  }
  throw new Error('This route is too long for the watch. Add it in parts');
}

/**
 * Null when it breaks a limit that fewer points would meet. `whole` says how far along the full line each point is.
 * The watch only has these points, and scales their length evenly to the true one, so what lies between two of them
 * is put there by the same scale.
 */
function write(route: Route, whole?: number[]): Uint8Array | null {
  const { points } = route;
  let { heights, stops, marks } = route;
  if (points.length < 2) throw new Error('A route needs two points');
  if (heights.length && heights.length !== HEIGHTS) throw new Error(`${heights.length} heights`);
  if (stops.length > MOST_LISTED || marks.length > MOST_LISTED) throw new Error('Too many stops or marks');
  if (points.length > MOST_POINTS) return null;

  const metres = points.map(([e, n]): EN => [Math.round(e), Math.round(n)]);
  const origin: EN = [middle(metres.map((p) => p[0])), middle(metres.map((p) => p[1]))];
  let shift = 0, units: EN[];
  do {
    units = metres.map(([e, n]): EN => [Math.round((e - origin[0]) / 2 ** shift), Math.round((n - origin[1]) / 2 ** shift)]);
  } while (units.some((p) => p.some((v) => v < -32768 || v > 32767)) && ++shift);
  const still = units.every(([x, y]) => x === units[0][0] && y === units[0][1]);
  if (still || !Math.round(route.metres)) throw new Error('This route goes nowhere');

  if (whole) {
    const drawn = alongs(units, route.metres);
    stops = stops.map((stop) => ({ ...stop, along: moved(stop.along, whole, drawn) }));
    marks = marks.map(({ from, to, kind }) => ({ from: moved(from, whole, drawn), to: moved(to, whole, drawn), kind }));
    heights = heights.map((_, i) => {
      const at = moved(route.metres * i / (HEIGHTS - 1), drawn, whole) / route.metres * (HEIGHTS - 1), low = Math.min(Math.floor(at), HEIGHTS - 2);
      return route.heights[low] + (route.heights[low + 1] - route.heights[low]) * (at - low);
    });
  }

  const out = new Writer().u8(VERSION).u8((heights.length ? HAS_HEIGHTS : 0) | (route.loop ? IS_LOOP : 0));
  out.str8(route.name, 40).u32(Math.round(route.metres));
  for (const figure of [route.climb, route.descent, route.minutes]) out.u16(Math.min(MOST_U16, Math.round(figure)));
  out.u8(shift).i32(origin[0]).i32(origin[1]).u16(units.length);
  let e = 0, n = 0;
  for (const [x, y] of units) {
    out.zigzag(x - e).zigzag(y - n);
    e = x;
    n = y;
  }
  out.u8(heights.length);
  for (const height of heights) out.i16(Math.round(height));
  out.u8(stops.length);
  for (const { along, kind, id, name } of stops) out.u32(Math.round(along)).u8(kind).u32(id).str8(name, 30);
  out.u8(marks.length);
  for (const { from, to, kind } of marks) out.u32(Math.round(from)).u32(Math.round(to)).u8(kind);
  return out.length > MOST_BYTES ? null : out.done();
}

/** How far along a line each point is, scaled to `metres` in all. Math.hypot may differ from engine to engine; this may not. */
function alongs(line: EN[], metres: number): number[] {
  let sum = 0;
  const all = line.map(([x, y], i) => {
    if (i) {
      const dx = x - line[i - 1][0], dy = y - line[i - 1][1];
      sum += Math.sqrt(dx * dx + dy * dy);
    }
    return sum;
  });
  return all.map((along) => (sum ? along * metres / sum : 0));
}

/** A distance along one line as that along another, whose points `from` and `to` give in turn. */
function moved(along: number, from: number[], to: number[]): number {
  let low = 0, high = from.length - 1;
  while (high - low > 1) {
    const mid = low + high >> 1;
    if (from[mid] <= along) low = mid;
    else high = mid;
  }
  const span = from[high] - from[low];
  return span ? to[low] + (to[high] - to[low]) * Math.min(1, (along - from[low]) / span) : to[low];
}

function middle(values: number[]): number {
  let low = Infinity, high = -Infinity;
  for (const v of values) { low = Math.min(low, v); high = Math.max(high, v); }
  return Math.floor((low + high) / 2);
}

/** The same route by another name, cut if it would no longer fit. */
export function renamed(blob: Uint8Array, name: string): Uint8Array {
  const rest = blob.subarray(3 + blob[2]);
  return new Writer().put(blob.subarray(0, 2)).str8(name, Math.min(40, MOST_BYTES - 3 - rest.length)).put(rest).done();
}

export function decode(blob: Uint8Array): Route {
  const read = new Reader(blob);
  if (read.u8() !== VERSION) throw new Error('This route needs a newer Bushline');
  const flags = read.u8(), name = read.str8(), metres = read.u32();
  const climb = read.u16(), descent = read.u16(), minutes = read.u16();
  const unit = 2 ** read.u8(), east = read.i32(), north = read.i32();
  const list = <T>(count: number, item: () => T): T[] => {
    const out: T[] = [];
    while (count--) out.push(item());
    return out;
  };
  let e = 0, n = 0;
  const points = list(read.u16(), (): EN => {
    e += read.zigzag();
    n += read.zigzag();
    return [east + e * unit, north + n * unit];
  });
  const heights = list(read.u8(), () => read.i16());
  const stops = list(read.u8(), () => ({ along: read.u32(), kind: read.u8(), id: read.u32(), name: read.str8() }));
  const marks = list(read.u8(), () => ({ from: read.u32(), to: read.u32(), kind: read.u8() }));
  if (read.left) throw new Error('This route is damaged');
  return { name, metres, climb, descent, minutes, loop: !!(flags & IS_LOOP), points, heights, stops, marks };
}

/** Douglas-Peucker: the points left when no dropped one is further than `tolerance` from the line. */
export function simplify(line: EN[], tolerance: number): EN[] {
  const worth = worths(line, tolerance);
  return line.filter((_, i) => worth[i] > tolerance);
}

/**
 * For each point, the tolerance at which Douglas-Peucker drops it, or 0 if that is under `least`.
 * It divides a line at the same points whatever the tolerance, so one pass serves every coarser one.
 */
function worths(line: EN[], least: number): Float64Array {
  const xs = Float64Array.from(line, (p) => p[0]), ys = Float64Array.from(line, (p) => p[1]);
  const worth = new Float64Array(line.length), todo: [first: number, last: number, limit: number][] = [[0, line.length - 1, Infinity]];
  worth[0] = worth[line.length - 1] = Infinity;
  while (todo.length) {
    const [first, last, limit] = todo.pop()!;
    const x0 = xs[first], y0 = ys[first], dx = xs[last] - x0, dy = ys[last] - y0, square = dx * dx + dy * dy;
    let furthest = least * least, at = 0;
    for (let i = first + 1; i < last; i++) {
      let x = xs[i] - x0, y = ys[i] - y0;
      const along = x * dx + y * dy;
      if (along >= square) { x -= dx; y -= dy; }
      else if (along > 0) { x -= along / square * dx; y -= along / square * dy; }
      const apart = x * x + y * y;
      if (apart > furthest) { furthest = apart; at = i; }
    }
    if (at) {
      const here = worth[at] = Math.min(limit, Math.sqrt(furthest));
      todo.push([first, at, here], [at, last, here]);
    }
  }
  return worth;
}

export function lengthOf(line: EN[]): number {
  let metres = 0;
  for (let i = 1; i < line.length; i++) metres += distance(line[i - 1], line[i]);
  return metres;
}

/** Metres up and down, counting only changes of over 4 m, as the app and the website do. */
export function climbOf(heights: number[]): { climb: number; descent: number } {
  let climb = 0, descent = 0, from = heights[0];
  for (const height of heights) {
    if (Math.abs(height - from) <= HYSTERESIS_M) continue;
    if (height > from) climb += height - from;
    else descent += from - height;
    from = height;
  }
  return { climb, descent };
}

/** Walking time by DIN 33466: WalkingTime.kt, in minutes. */
export function minutesFor(metres: number, climb: number, descent: number): number {
  const flat = metres / 4000, vertical = climb / 300 + descent / 500;
  return 60 * (Math.max(flat, vertical) + Math.min(flat, vertical) / 2);
}

/** Joins the closest marks of a kind until a route can list them all: too much is marked, never too little. */
function fewer(marks: Mark[]): Mark[] {
  const out = marks.map((mark) => ({ ...mark })).sort((a, b) => a.kind - b.kind || a.from - b.from);
  while (out.length > MOST_LISTED) {
    let next = 1, least = Infinity;
    for (let i = 1; i < out.length; i++) {
      const gap = out[i].from - out[i - 1].to;
      if (out[i].kind === out[i - 1].kind && gap < least) { least = gap; next = i; }
    }
    out[next - 1].to = out[next].to;
    out.splice(next, 1);
  }
  return out.sort((a, b) => a.from - b.from);
}
