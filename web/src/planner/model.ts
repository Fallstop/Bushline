import { bearing, compassPoint, distance, type LngLat } from '../lib/geo.ts';

export type Bounds = [number, number, number, number];
export type Waypoint = {
  at: LngLat;
  anchor?: number;
  name?: string;
  site?: boolean;
  ele?: number;
  time?: string;
  /** Override for the leg arriving at this point. Absent on the start point. */
  followIn?: boolean;
};
/** What a point taken from the visitor's position is called. */
export const MY_LOCATION = 'My location';
export type RunKind = 'track' | 'route' | 'cycle' | 'vehicle' | 'road' | 'ferry' | 'straight' | 'imported' | 'recorded';
export interface Run {
  kind: RunKind;
  line: LngLat[];
  metres: number;
  name?: string;
  closed?: boolean;
  /** GPX columns kept only when at least one sample carries them. */
  ele?: (number | null)[];
  time?: (string | null)[];
  /** A segment break never contributes a line, distance or elevation change. */
  breakBefore?: boolean;
}
export interface Leg {
  runs: Run[];
  error?: boolean;
}

interface Entry {
  id: string;
  name: string;
  updated: number;
}
export interface Place extends Entry {
  type: 'place';
  point: Waypoint;
  note: string;
}
export interface WalkInfo {
  started: number;
  ended: number;
  activeMs: number;
  fixes: number;
  segments: number;
}
export interface Track extends Entry {
  type: 'route';
  points: Waypoint[];
  legs: Leg[];
  follow: boolean;
  source?: string;
  guideId?: string;
  walk?: WalkInfo;
}
export type Item = Place | Track;
export type IndexRow = Place | (Entry & { type: 'route'; metres: number; bounds: Bounds; source?: string; guideId?: string; walk?: WalkInfo });

export const same = (a: LngLat, b: LngLat) => a[0] === b[0] && a[1] === b[1];
export const valid = ([lon, lat]: LngLat) => Number.isFinite(lon) && Number.isFinite(lat) &&
  Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && !!(lat || lon);
export const onMainland = ([lon, lat]: LngLat) => lat >= -48 && lat <= -33 && lon >= 165.9 && lon <= 180;

export function direct(a: LngLat, b: LngLat, error = false): Leg {
  return { runs: [{ kind: 'straight', line: [a, b], metres: distance(a, b) }], ...(error && { error }) };
}

export function measure(line: LngLat[]): number {
  let metres = 0;
  for (let i = 1; i < line.length; i++) metres += distance(line[i - 1], line[i]);
  return metres;
}

export function summary(legs: Leg[]) {
  let metres = 0, straight = 0, climb = 0, descent = 0, elevation = false;
  let closed = false, ferry = false, offTrack = false, vehicle = false, failed = false;
  const bounds: Bounds = [180, 90, -180, -90];
  for (const leg of legs) {
    if (leg.error) failed = true;
    for (const run of leg.runs) {
      metres += run.metres;
      if (run.kind === 'straight') straight += run.metres;
      if (run.closed) closed = true;
      if (run.kind === 'ferry') ferry = true;
      if (run.kind === 'route') offTrack = true;
      if (run.kind === 'vehicle') vehicle = true;
      for (const [x, y] of run.line) {
        if (x < bounds[0]) bounds[0] = x;
        if (y < bounds[1]) bounds[1] = y;
        if (x > bounds[2]) bounds[2] = x;
        if (y > bounds[3]) bounds[3] = y;
      }
      if (run.ele) for (let i = 1; i < run.ele.length; i++) {
        const a = run.ele[i - 1], b = run.ele[i];
        if (a != null && b != null) {
          elevation = true;
          if (b > a) climb += b - a;
          else descent += a - b;
        }
      }
    }
  }
  return { metres, straight, bounds, failed, closed, ferry, offTrack, vehicle, elevation, climb, descent };
}

export const lengthText = (m: number) => m < 1000 ? `${Math.round(m)} m` : `${(m / 1000).toFixed(m < 10_000 ? 2 : 1)} km`;

export function direction(a: LngLat, b: LngLat) {
  const deg = bearing(a, b);
  return `${String(Math.round(deg) % 360).padStart(3, '0')}° true · ${compassPoint(deg)}`;
}

export function indexOf(item: Item): IndexRow {
  if (item.type === 'place') return item;
  const { metres, bounds } = summary(item.legs);
  return { id: item.id, type: 'route', name: item.name, updated: item.updated, metres, bounds, source: item.source, ...(item.guideId && {guideId:item.guideId}), ...(item.walk && { walk: item.walk }) };
}

export function routeName(points: Waypoint[]) {
  const first = points[0]?.name, last = points.at(-1)?.name;
  if (first && last) return first === last ? `${first} loop` : `${first} to ${last}`;
  if (first || last) return first ? `From ${first}` : `To ${last}`;
  return `Route, ${new Date().toLocaleDateString('en-NZ', { day: 'numeric', month: 'short' })}`;
}
