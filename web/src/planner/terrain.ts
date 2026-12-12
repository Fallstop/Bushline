import type { Cell, Source } from '../lib/api.ts';
import { terrainMetres } from '../lib/terrainPixels.ts';
import { distance, type LngLat } from '../lib/geo.ts';
import { same, type Leg } from './model.ts';

export interface Profile {
  metres: Float64Array;
  longitude: Float64Array;
  latitude: Float64Array;
  height: Float32Array;
  start: Uint8Array;
  /** 1 only for finite samples where every weighted pixel has an NZVD2016 survey. */
  verified?: Uint8Array;
}

function arrays(n: number): Profile {
  return { metres: new Float64Array(n), longitude: new Float64Array(n), latitude: new Float64Array(n),
    height: new Float32Array(n), start: new Uint8Array(n) };
}

export function parts(legs: Leg[]) {
  const result: LngLat[][] = [];
  for (const leg of legs) for (const run of leg.runs) {
    const current = result.at(-1);
    if (!current || run.breakBefore || !same(current.at(-1)!, run.line[0])) result.push(run.line.slice());
    else for (let i = 1; i < run.line.length; i++) current.push(run.line[i]);
  }
  return result;
}

export function recorded(legs: Leg[]): Profile | undefined {
  let total = 0, available = false;
  for (const leg of legs) for (const run of leg.runs) {
    total += run.line.length;
    available ||= !!run.ele;
  }
  if (!available) return;
  const p = arrays(total);
  let i = 0, d = 0;
  for (const leg of legs) for (const run of leg.runs) {
    for (let j = 0; j < run.line.length; j++, i++) {
      const [x,y] = run.line[j];
      if (j === 0) p.start[i] = 1;
      else d += distance(run.line[j-1], run.line[j]);
      p.longitude[i] = x;
      p.latitude[i] = y;
      p.metres[i] = d;
      p.height[i] = run.ele?.[j] ?? NaN;
    }
  }
  return p;
}

// Match Android's reviewed national alignment and expiry. Heights assume NZGD2000 positions,
// for approximate hiking use only. No position or height correction is applied.
export function samples(lines: LngLat[][], zoom: number, tileSize: number, year = new Date().getUTCFullYear()): Profile {
  if (year >= 2040) throw Error('The height alignment policy has expired.');
  if (lines.length > 25000) throw Error('Too many separate sections for a profile.');
  let maxLat = 0, length = 0;
  const tracks = lines.map((line) => {
    const at = new Float64Array(line.length);
    for (let i = 0; i < line.length; i++) {
      const [x,y] = line[i];
      if (!(x >= 166 && x <= 179 && y >= -47.6 && y <= -34)) throw Error('Part of the route is outside the terrain coverage area.');
      maxLat = Math.max(maxLat, -y);
      if (i) at[i] = at[i-1] + distance(line[i-1], line[i]);
    }
    const size = at.at(-1) ?? 0;
    length += size;
    return { line, at, size };
  }).filter((t) => t.size > 0);
  if (!length || length > 1e6) throw Error('Profiles are available for routes up to 1,000 km.');
  const pixel = 40075016.686 * Math.cos(maxLat*Math.PI/180) / (tileSize * 2**zoom);
  // Keep every interval at or below one pixel. Never bridge an untested strip of no-data.
  const count = tracks.reduce((n, t) => n + Math.ceil(t.size/pixel) + 1, 0);
  if (count > 160000) throw Error('Too many terrain samples. Try a shorter trip.');
  const p = arrays(count);
  let k = 0, before = 0;
  for (const { line, at, size } of tracks) {
    const n = Math.ceil(size/pixel);
    let i = 1;
    p.start[k] = 1;
    for (let j = 0; j <= n; j++, k++) {
      const d = j === n ? size : j*size/n;
      while (i < at.length-1 && at[i] < d) i++;
      const f = (d-at[i-1])/(at[i]-at[i-1] || 1), a = line[i-1], b = line[i];
      p.metres[k] = before+d;
      p.longitude[k] = a[0] + f*(b[0]-a[0]);
      p.latitude[k] = a[1] + f*(b[1]-a[1]);
    }
    before += size;
  }
  return p;
}

export interface Survey { cellZoom: number; verified: Set<number> }

/** A cell with mixed or unknown sources cannot certify any of its heights. */
export function surveyOf(index: { cellZoom: number; cells: Cell[] }, sources: Pick<Source, 'id' | 'verticalDatum'>[]): Survey {
  const ids = new Set(sources.filter(s => s.verticalDatum === 'NZVD2016').map(s => s.id));
  const verified = new Set<number>(), side = 2**index.cellZoom;
  for (const c of index.cells) {
    if (c.sourceIds.length && c.sourceIds.every(id => ids.has(id))) verified.add(c.y * side + c.x);
  }
  return { cellZoom: index.cellZoom, verified };
}

export type TileReader = (x: number, y: number) => Promise<Uint8ClampedArray | null>;

/** Decode each lossless tile once for the whole route. Positive weight on any transparent
 * pixel makes that sample a gap, including at tile boundaries. */
export async function fill(p: Profile, zoom: number, size: number, get: TileReader,
    progress?: (n: number, total: number) => void, survey?: Survey, used?: (x: number, y: number) => void) {
  const side = 2**zoom, world = size*side, count = p.metres.length;
  const u = new Float64Array(count), v = new Float64Array(count);
  const groups = new Map<number, number[]>();
  const enqueue = (id: number, i: number) => {
    const group = groups.get(id);
    if (group) group.push(i);
    else groups.set(id, [i]);
  };
  for (let i = 0; i < count; i++) {
    u[i] = (p.longitude[i]+180)/360*world - 0.5;
    v[i] = (1-Math.asinh(Math.tan(p.latitude[i]*Math.PI/180))/Math.PI)/2*world - 0.5;
    const x = Math.floor(u[i]/size), y = Math.floor(v[i]/size);
    const x1 = Math.floor(Math.ceil(u[i])/size), y1 = Math.floor(Math.ceil(v[i])/size);
    enqueue(y*side+x, i);
    if (x1 !== x) enqueue(y*side+x1, i);
    if (y1 !== y) enqueue(y1*side+x, i);
    if (x1 !== x && y1 !== y) enqueue(y1*side+x1, i);
  }
  const checks = survey && new Uint8Array(count).fill(1);
  let completed = 0, missing = 0;
  const jobs = groups.entries(), sums = new Float64Array(count);
  async function work() {
    for (const [id, indices] of jobs) {
      const x = id%side, y = Math.floor(id/side);
      let data: Uint8ClampedArray | null;
      try { data = await get(x,y); }
      catch { data = null; missing++; }
      if (data && data.length !== size*size*4) { missing++; data = null; }
      if (survey && checks) {
        const shift = zoom - survey.cellZoom;
        if (!survey.verified.has((y >> shift) * 2**survey.cellZoom + (x >> shift))) {
          for (const i of indices) checks[i] = 0;
        }
      }
      for (const i of indices) {
        if (!data) { sums[i] = NaN; continue; }
        const left = Math.floor(u[i]), top = Math.floor(v[i]), fx = u[i]-left, fy = v[i]-top;
        for (let dy = 0; dy < 2; dy++) for (let dx = 0; dx < 2; dx++) {
          const weight = (dx ? fx : 1-fx)*(dy ? fy : 1-fy);
          const col = left+dx-x*size, row = top+dy-y*size;
          if (!weight || col < 0 || row < 0 || col >= size || row >= size) continue;
          const r = (row*size+col)*4;
          sums[i] += weight * terrainMetres(data, r);
        }
      }
      progress?.(++completed, groups.size);
    }
  }
  await Promise.all(Array.from({ length: Math.min(groups.size, 4) }, work));
  p.height.set(sums);
  if (checks) {
    for (let i = 0; i < count; i++) if (!Number.isFinite(p.height[i])) checks[i] = 0;
    p.verified = checks;
  } else delete p.verified;
  // A tile which contributed only gaps supplies no heights to credit.
  if (used) for (const [id, indices] of groups) {
    if (indices.some(i => Number.isFinite(p.height[i]))) used(id%side, Math.floor(id/side));
  }
  return missing;
}

export function totals(p: Profile) {
  let low = Infinity, high = -Infinity, ascent = 0, descent = 0, covered = 0, verified = 0, ref = NaN, complete = true;
  for (let i = 0; i < p.height.length; i++) {
    const h = p.height[i];
    if (p.start[i] || !Number.isFinite(h)) ref = NaN;
    if (!Number.isFinite(h)) { complete = false; continue; }
    if (!p.start[i] && Number.isFinite(p.height[i-1])) {
      const span = p.metres[i]-p.metres[i-1];
      covered += span;
      if (p.verified?.[i] && p.verified[i-1]) verified += span;
    }
    low = Math.min(low,h); high = Math.max(high,h);
    if (!Number.isFinite(ref)) ref = h;
    // Four metre hysteresis as in DemProfile.climb, excluding gaps and GPX segment joins.
    if (Math.abs(h-ref) > 4) {
      if (h > ref) ascent += h-ref;
      else descent += ref-h;
      ref = h;
    }
  }
  return { low, high, ascent, descent, covered, verified, complete, length: p.metres.at(-1) ?? 0 };
}

/** Same flat/vertical allowances and quarter-hour rounding as WalkingTime on Android. */
export function walkingTime({ ascent, descent, length }: ReturnType<typeof totals>) {
  const horizontal = length/4000, vertical = ascent/300 + descent/500;
  const quarters = Math.max(1, Math.round(4*(Math.max(horizontal,vertical) + Math.min(horizontal,vertical)/2)));
  if (quarters < 4) return quarters*15 + ' min';
  return Math.floor(quarters/4) + ['', '¼','½','¾'][quarters % 4] + ' h';
}
