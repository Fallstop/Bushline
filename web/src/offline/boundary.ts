import type { LngLat } from '../lib/geo.ts';
import { same, type Bounds } from '../planner/model.ts';
import { validBounds } from './geometry.ts';

export const limit = 64;
export interface Drawing {
  points: LngLat[];
  past: LngLat[][];
  future: LngLat[][];
  selected?: number;
  mode?: 'move' | 'insert';
}

export const blank: Drawing = { points: [], past: [], future: [] };

type Edit = { op: 'undo' | 'redo' | 'remove' | 'clear' }
  | { op: 'select'; index: number }
  | { op: 'move' | 'insert' }
  | { op: 'drag'; index: number; at: LngLat }
  | { op: 'tap'; at: LngLat };

/** The renderer previews movement while dragging. Only a completed gesture
 * enters history, so undo is independent of refresh rate. */
export function edit(d: Drawing, action: Edit): Drawing {
  const { points, past, future, selected, mode } = d;
  function commit(next: LngLat[]): Drawing {
    return { points: next, past: [...past.slice(1-limit), points], future: [] };
  }
  switch (action.op) {
    case 'undo': return past.length ? { points: past.at(-1)!, past: past.slice(0,-1), future: [...future,points] } : d;
    case 'redo': return future.length ? { points: future.at(-1)!, past: [...past,points], future: future.slice(0,-1) } : d;
    case 'select': return { ...d, selected: selected === action.index || !points[action.index] ? undefined : action.index, mode: undefined };
    case 'move': case 'insert': return selected === undefined || action.op === 'insert' && points.length === limit ? d
      : { ...d, mode: mode === action.op ? undefined : action.op };
    case 'clear': return points.length ? commit([]) : d;
    case 'remove': return selected === undefined ? d : commit(points.filter((_,i) => i !== selected));
    case 'drag': case 'tap': {
      const { at } = action;
      const index = action.op === 'drag' ? action.index : mode === 'move' ? selected : undefined;
      if (index !== undefined) {
        if (!points[index] || same(points[index],at)) return d;
        return commit(points.map((p,i) => i === index ? at : p));
      }
      if (points.length === limit || points.some(p => same(p,at))) return d;
      const next = points.slice();
      next.splice(mode === 'insert' && selected !== undefined ? selected+1 : points.length, 0, at);
      return commit(next);
    }
  }
}

function side(a: LngLat, b: LngLat, c: LngLat) {
  const x = (b[0]-a[0])*(c[1]-a[1]), y = (b[1]-a[1])*(c[0]-a[0]);
  return Math.abs(x-y) <= (Math.abs(x)+Math.abs(y))*1e-12 ? 0 : Math.sign(x-y);
}

function crosses(a: LngLat, b: LngLat, c: LngLat, d: LngLat) {
  for (let i=0; i<2; i++) {
    if (Math.max(Math.min(a[i],b[i]),Math.min(c[i],d[i])) > Math.min(Math.max(a[i],b[i]),Math.max(c[i],d[i]))) return false;
  }
  return side(a,b,c)*side(a,b,d) <= 0 && side(c,d,a)*side(c,d,b) <= 0;
}

/** Check the same straight Mercator edges the map draws, including the closing
 * edge. A ring that touches itself is ambiguous for a tile selector. */
export function inspect(points: LngLat[], mode: 'offline' | 'measure' = 'offline'): { bounds: Bounds; problem?: string; area?: number } {
  const count = points.length;
  const xs = points.map(p => p[0]), ys = points.map(p => p[1]);
  const bounds: Bounds = [Math.min(...xs),Math.min(...ys),Math.max(...xs),Math.max(...ys)];
  if (count < 3) return { bounds, problem: count ? 'Add ' + (3-count) + (count === 2 ? ' more corner' : ' more corners') : 'Tap the map to add corners' };
  const [w,s,e,n] = bounds;
  if (w === e || s === n) return { bounds, problem: 'Spread the corners further apart' };
  if (e-w >= 180) return { bounds, problem: 'Keep the loop on one side of the date line' };
  if (s < -85.051129 || n > 85.051129) return { bounds, problem: 'Outside the map projection' };
  if (mode === 'offline' && !validBounds(bounds)) return { bounds, problem: 'Keep the whole outline within New Zealand' };
  const rad = Math.PI/180;
  const merc = (y: number) => Math.asinh(Math.tan(y*rad));
  const ref = Math.sin(s*rad);
  const ring: LngLat[] = points.map(([x,y]) => [(x-w)*rad,merc(y)]);
  let area = 0;
  for (let i=0; i<count; i++) {
    const a = ring[i], b = ring[(i+1)%count];
    if (same(a,b)) return { bounds, problem: 'Two corners coincide' };
    for (let j=i+2; j<count; j++) {
      if (i === 0 && j === count-1) continue;
      if (crosses(a,b,ring[j],ring[(j+1)%count])) return { bounds, problem: mode === 'measure' ? 'Edges cross. Move a point or undo.' : 'Edges cross. Drag a corner or undo.' };
    }
    // Ground area along a straight map edge. See AreaGeometry.surface on Android.
    const half = (b[1] - a[1])/2, mid = Math.tanh((b[1] + a[1])/2);
    const mean = Math.abs(half) < 1e-8 ? mid : Math.atanh(mid*Math.tanh(half))/half;
    area += (b[0] - a[0]) * (mean - ref);
  }
  area = Math.abs(area) * 6371008.8 ** 2;
  return area < 1 ? { bounds, problem: 'Spread the corners further apart' } : { bounds, area };
}

export function areaText(squareMetres: number): string {
  return squareMetres < 10000 ? Math.round(squareMetres) + ' m²' :
    squareMetres < 1e6 ? (squareMetres/1e4).toFixed(1) + ' ha' :
    (squareMetres/1e6).toLocaleString('en-NZ', { maximumFractionDigits: 1 }) + ' km²';
}

/** Measurements can be made outside the archive's extent. Only usable NZ
 * outlines are offered to the download planner. */
export function measureLoop(outline: LngLat[]) {
  const result = inspect(outline, 'measure');
  return { ...result, outline, canDownload: !!result.area && outline.length <= limit && validBounds(result.bounds) };
}
