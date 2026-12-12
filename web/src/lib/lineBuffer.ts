import type { LngLat } from './geo';
import { packLines } from './lineStops.ts';

// Same per-piece count as packLines. National files use six decimal places.
// Keep a precise double buffer for any other coordinates (including legacy files).
export type LineBuffer = Int32Array | Float64Array;
export const coordinateScale = (a: LineBuffer) => a instanceof Int32Array ? 1e6 : 1;

export function storeLines(parts: LngLat[][]): LineBuffer {
  let n = parts.length;
  for (const part of parts) n += part.length * 2;
  const a = new Int32Array(n);
  let i = 0;
  for (const part of parts) {
    a[i++] = part.length;
    for (const p of part) {
      const x = Math.round(p[0]*1e6), y = Math.round(p[1]*1e6);
      if (x/1e6 !== p[0] || y/1e6 !== p[1] || (x|0) !== x || (y|0) !== y) return packLines(parts);
      a[i++] = x; a[i++] = y;
    }
  }
  return a;
}

export function expandLines(a: LineBuffer): LngLat[][] {
  const scale = coordinateScale(a);
  const parts: LngLat[][] = [];
  for (let i=0; i<a.length;) {
    const n = a[i++], line: LngLat[] = [];
    for (let j=0; j<n; j++) line.push([a[i++]/scale, a[i++]/scale]);
    parts.push(line);
  }
  return parts;
}
