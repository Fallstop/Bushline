import type { LngLat } from '../lib/geo.ts';
import type { Bounds } from '../planner/model.ts';

interface Base {
  id: string;
  name: string;
  updated: number;
  created: number;
  opacity: number;
  visible: boolean;
  credit: string;
}
export type Quad = [LngLat, LngLat, LngLat, LngLat];
export type Sheet = Base & {
  kind: 'image';
  corners: Quad;
  width: number;
  height: number;
  bytes: number;
};
export type Tiles = Base & {
  kind: 'tiles';
  url: string;
  min: number;
  max: number;
};
export type Layer = Sheet | Tiles;
export const corners = ['Top left', 'Top right', 'Bottom right', 'Bottom left'] as const;

export function tileURL(template: string, z: number, x: number, y: number) {
  return template.replace('{z}', String(z)).replace('{x}', String(x)).replace('{y}', String(y));
}

export function provider(template: string): string | undefined {
  if (template.length > 4096 || !/^https:\/\/[^\s{}\\/#?]+\//i.test(template) ||
      /[\s#\\]/.test(template) || !['{x}','{y}','{z}'].every(key => template.includes(key))) return;
  const sample = tileURL(template, 9, 502, 318);
  if (/[{}]/.test(sample)) return;
  try {
    const url = new URL(sample);
    if (url.username || url.password || url.protocol !== 'https:') return;
    return url.host;
  } catch { return; }
}

export function bounds(q: Quad): Bounds {
  const xs = q.map(p => p[0]), ys = q.map(p => p[1]);
  return [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)];
}

/** MapLibre interpolates an image between four corners in Mercator. Keep their
 * screen order, including on a rotated map. No folds or wrapped world copies. */
export function validCorners(q: Quad): boolean {
  if (q.length !== 4 || q.some(([x,y]) => !Number.isFinite(x) || !Number.isFinite(y) ||
      Math.abs(x)>180 || Math.abs(y)>85.05112878)) return false;
  const [w,,e] = bounds(q);
  if (e-w >= 180) return false;
  const projected = q.map(([x,y]) => [x,Math.asinh(Math.tan(y*Math.PI/180)) * 180/Math.PI]);
  return projected.every(([x,y],i) => {
    const b = projected[(i+1)%4], c = projected[(i+2)%4];
    return (b[0]-x)*(c[1]-y) - (b[1]-y)*(c[0]-x) < -1e-12;
  });
}

export function issue(layer: Layer): string | undefined {
  if (!layer.name.trim()) return 'Name the layer.';
  if (layer.opacity < 0.05 || layer.opacity > 1 || !Number.isFinite(layer.opacity)) return 'Choose an opacity from 5% to 100%.';
  if (layer.kind === 'image') {
    if (!validCorners(layer.corners)) return 'Keep the four corners in order and on the same side of the date line.';
    return;
  }
  if (!provider(layer.url)) return 'Use an HTTPS tile address with {z}, {x} and {y} once each.';
  if (![layer.min,layer.max].every(Number.isInteger) || layer.min < 0 || layer.max > 22 || layer.min > layer.max)
    return 'Choose a zoom range from 0 to 22, with the smallest number first.';
}
