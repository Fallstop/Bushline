import { distance, type EN } from '../../common/phone/geo.ts';
import type { Heights } from '../../common/phone/heights.ts';
import { shorten } from '../../common/phone/plain.ts';
import { climbOf, HEIGHTS, lengthOf, MARK, minutesFor, type Mark, type Route } from '../../common/phone/route.ts';
import { stopsAlong, type Spot } from './stops.ts';

const GAP_M = 100;       // a shorter one, as when a walk was paused for lunch, is nothing to warn of
const SAMPLE_M = 25, MOST_SAMPLES = 2500;
const LOOP_M = 50;
export const PATIENCE_MS = 15000;
export const STOP_NAME = 30;  // bytes

export interface Line {
  points: EN[];
  /** Of each point, where a file or a fix gave one. */
  heights: (number | null)[];
  /** The points that start afresh after a gap. */
  breaks: number[];
}

export function reversed({ points, heights, breaks }: Line): Line {
  return { points: points.slice().reverse(), heights: heights.slice().reverse(), breaks: breaks.map((at) => points.length - at).reverse() };
}

/** Without the points under `gate` metres from the last one kept, so that a rest or a shaky fix adds no distance. */
export function settled({ points, heights, breaks }: Line, gate: number): Line {
  const out: Line = { points: [], heights: [], breaks: [] }, starts = new Set(breaks);
  points.forEach((point, i) => {
    const fresh = starts.has(i), ends = i === points.length - 1 || starts.has(i + 1);
    if (i && !fresh && !ends && distance(out.points[out.points.length - 1], point) < gate) return;
    if (fresh && i) out.breaks.push(out.points.length);
    out.points.push(point);
    out.heights.push(heights[i]);
  });
  return out;
}

/** Each point drawn towards its neighbours: a fix strays one way and the next another, and a path does not. */
export function smoothed(line: Line): Line {
  const { points, breaks } = line, starts = new Set(breaks);
  return { ...line, points: points.map((point, i): EN => {
    const a = points[i - 1], b = points[i + 1];
    if (!a || !b || starts.has(i) || starts.has(i + 1)) return point;
    return [(a[0] + 2 * point[0] + b[0]) / 4, (a[1] + 2 * point[1] + b[1]) / 4];
  }) };
}

const gapsOf = ({ points, breaks }: Line): Mark[] => {
  const marks: Mark[] = [];
  let along = 0;
  for (let i = 1, next = 0; i < points.length; i++) {
    const length = distance(points[i - 1], points[i]);
    if (breaks[next] === i) {
      next++;
      if (length >= GAP_M) marks.push({ from: along, to: along + length, kind: MARK.noTrack });
    }
    along += length;
  }
  return marks;
};

/** `count` evenly spaced along a line, from the height of each of its points. */
function spread(points: EN[], heights: number[], count: number): number[] {
  const step = lengthOf(points) / (count - 1), out: number[] = [];
  let along = 0;
  for (let i = 1; i < points.length; i++) {
    const length = distance(points[i - 1], points[i]);
    for (; out.length < count && out.length * step <= along + length; ) {
      out.push(heights[i - 1] + (heights[i] - heights[i - 1]) * (length ? (out.length * step - along) / length : 0));
    }
    along += length;
  }
  while (out.length < count) out.push(heights[heights.length - 1]);
  return out;
}

/** Of the ground, or of the line itself when there is no signal to ask, or none. Every SAMPLE_M or so, both ends included. */
async function heightsOf(line: Line, metres: number, heights: () => Promise<Heights>, patience: number): Promise<number[]> {
  const samples = Math.max(HEIGHTS, Math.min(MOST_SAMPLES, Math.ceil(metres / SAMPLE_M) + 1));
  try {
    const profile = await soon(heights().then((all) => all.profile(line.points, samples)), patience);
    // The sea has none.
    if (profile.some((height) => height !== undefined)) return profile.map((height) => height ?? 0);
  } catch { /* No signal. */ }
  return line.heights.every((height) => height !== null) ? spread(line.points, line.heights as number[], samples) : [];
}

/** Each the mean of five: on a steep side the ground a few metres off the track goes up and down where the track does not. */
function even(heights: number[]): number[] {
  return heights.map((_, i) => {
    const reach = Math.min(2, i, heights.length - 1 - i);
    let sum = 0;
    for (let k = i - reach; k <= i + reach; k++) sum += heights[k];
    return sum / (2 * reach + 1);
  });
}

/** A weak signal must not hold up what is already known. */
function soon<T>(work: Promise<T>, patience: number): Promise<T> {
  return Promise.race([work, new Promise<never>((_, reject) => { setTimeout(() => reject(new Error('Too slow')), patience); })]);
}

/** `metres` is the length already told of it, which stands if the line's own is within a seventh. */
export interface Told { name: string; finish?: string; marks?: Mark[]; waypoints?: Spot[]; loops?: boolean; metres?: number }

/** A line with all there is to say of it. It loops only if `loops`, and it ends where it began. The heights are waited for up to `patience` ms. */
export async function describe(line: Line, heights: () => Promise<Heights>, told: Told, patience = PATIENCE_MS): Promise<Route> {
  const { points } = line;
  const loop = !!told.loops && points.length > 2 && distance(points[0], points[points.length - 1]) < LOOP_M && lengthOf(points) > 4 * LOOP_M;
  if (loop) line = { ...line, points: points.concat([points[0]]), heights: line.heights.concat([line.heights[0]]) };
  const length = lengthOf(line.points), all = await heightsOf(line, length, heights, patience);
  const metres = told.metres && Math.abs(told.metres / length - 1) < 1 / 7 ? told.metres : length;
  const { climb, descent } = climbOf(even(all));
  return {
    name: told.name, metres, climb, descent, minutes: minutesFor(metres, climb, descent), loop, points: line.points,
    heights: Array.from({ length: all.length ? HEIGHTS : 0 }, (_, i) => {
      const at = i * (all.length - 1) / (HEIGHTS - 1), low = Math.floor(at);
      return all[low] + (all[Math.min(low + 1, all.length - 1)] - all[low]) * (at - low);
    }),
    stops: stopsAlong(line.points, length, loop, told.waypoints ?? [], told.finish)
      .map((stop) => ({ ...stop, name: shorten(stop.name, STOP_NAME), along: stop.along * metres / length })),
    marks: (told.marks ?? []).concat(gapsOf(line)).map(({ from, to, kind }) => ({ from: from * metres / length, to: to * metres / length, kind })),
  };
}
