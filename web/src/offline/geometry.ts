import type { LngLat } from '../lib/geo.ts';
import type { Bounds, IndexRow } from '../planner/model.ts';
import type { Pack } from './catalog.ts';

export function tripBounds(row: IndexRow): Bounds {
  const [w,s,e,n] = row.type === 'place' ? [...row.point.at, ...row.point.at] : row.bounds;
  const dy = row.type === 'place' ? 2000 / 111195 : 500 / 110500;
  const dx = dy / Math.cos(Math.max(Math.abs(s), Math.abs(n)) * Math.PI / 180);
  return [w-dx,s-dy,e+dx,n+dy];
}

/** Only the calculated outline enters page state. Do not retain a whole recorded
 * line in each history entry or serialize it to name the page. */
export async function routeMap(lines: LngLat[][]) {
  let w = 180, s = 90, e = -180, n = -90;
  lines = lines.filter((line) => line.length);
  const count = lines.reduce((t,line) => t + line.length + 1, -1);
  if (count < 1) throw Error('No route line');
  const data = new Float64Array(count * 2);
  let i = 0;
  for (const line of lines) {
    if (i) { data[i++] = NaN; data[i++] = NaN; }
    for (const [x,y] of line) {
      if (x < w) w = x;
      if (x > e) e = x;
      if (y < s) s = y;
      if (y > n) n = y;
      data[i++] = x; data[i++] = y;
    }
  }
  const dy = 500 / 110500, dx = dy / Math.cos(Math.max(Math.abs(s), Math.abs(n)) * Math.PI/180);
  const bounds: Bounds = [w-dx,s-dy,e+dx,n+dy];
  const core = await import('../topo/pkg/topo_web.js');
  await core.default();
  const shape = core.trip_outline(data);
  const outline: LngLat[] = [];
  for (let j=0; j<shape.length; j+=2) outline.push([shape[j],shape[j+1]]);
  return { bounds, outline: outline.length ? outline : undefined };
}

export function batches(pack: Pack) { return rangeBatches(pack.ranges, pack.pointer.bytes); }

export function rangeBatches(ranges: [number, number][], limit: number) {
  const result: { start: number; end: number; pieces: [number,number][] }[] = [];
  for (const pair of ranges.slice().sort((a,b) => a[0]-b[0])) {
    const [start, length] = pair, end = start+length;
    if (!Number.isSafeInteger(end) || start < 0 || !Number.isSafeInteger(start) || length <= 0 ||
        length > 16*1024*1024 || end > limit) throw Error('Invalid tile offsets in map archive.');
    const last = result.at(-1);
    if (last && last.end === start && end-last.start <= 1024*1024) {
      last.end = end;
      last.pieces.push(pair);
    } else result.push({ start, end, pieces: [pair] });
  }
  return result;
}

export function validBounds([w,s,e,n]: Bounds) {
  return w < e && s < n && w > 155 && e < 185 && n < -25 && s > -56;
}
