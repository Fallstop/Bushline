import type { Bounds } from '../planner/model.ts';
import type { LngLat } from '../lib/geo.ts';
import type { LayerJson } from '../lib/api.ts';

export const HEIGHTS = 'bushline-elevation-v1';
export type HeightTile = { url: string; bytes: number; sha256: string };
const Z = 13;
const MAX_TILES = 96;

export function readableTerrain(l?: LayerJson) {
  const d = l?.bushline.dem;
  return !!l && d?.encoding === 'mapbox' && d.nodata === 'alpha0' && d.interval === 0.1 &&
    d.baseShift === -10000 && l.bushline.tileSize === 512 && l.maxzoom === Z;
}

// Clip in tile coordinates. This includes slivers and segments crossing a tile
// with all their vertices outside it. Cap the scan before a wide view can turn
// into a very large network request.
function clip(poly: LngLat[], axis: 0 | 1, edge: number, keepHigher: boolean) {
  const result: LngLat[] = [];
  let a = poly[poly.length-1];
  for (const b of poly) {
    const inside = keepHigher ? b[axis] >= edge : b[axis] <= edge;
    if (inside !== (keepHigher ? a[axis] >= edge : a[axis] <= edge)) {
      const t = (edge-a[axis])/(b[axis]-a[axis]);
      result.push([a[0]+t*(b[0]-a[0]),a[1]+t*(b[1]-a[1])]);
    }
    if (inside) result.push(b);
    a = b;
  }
  return result;
}

export type Address = [z: number, x: number, y: number];

export function tileWindow(zoom: number, border: number, limit: number, [w,s,e,n]: Bounds, outline?: LngLat[]): Address[] | undefined {
  const world = 2**zoom;
  const polygon: LngLat[] = outline ?? [[w,n],[e,n],[e,s],[w,s]];
  if (polygon.length < 3 || polygon.length > 512 ||
      polygon.some(([x,y]) => !(x >= -180 && x <= 180 && y >= -85 && y <= 85))) return;
  const projected = polygon.map(([x,y]): LngLat => [
    (x + 180) / 360 * world, (1 - Math.asinh(Math.tan(y*Math.PI/180)) / Math.PI) / 2 * world,
  ]);
  const xs = projected.map(p => p[0]), ys = projected.map(p => p[1]);
  const x0 = Math.max(0, Math.floor(Math.min(...xs)-border)), y0 = Math.max(0, Math.floor(Math.min(...ys)-border));
  const x1 = Math.min(world-1,Math.floor(Math.max(...xs)+border)), y1 = Math.min(world-1,Math.floor(Math.max(...ys)+border));
  if (![x0,y0,x1,y1].every(Number.isSafeInteger) || Math.max(x1-x0,y1-y0) >= limit) return;
  const tiles: Address[] = [];
  for (let x=x0; x<=x1; x++) {
    const col = clip(clip(projected,0,x-border,true),0,x+1+border,false);
    if (!col.length) continue;
    let bottom = Infinity, top = -Infinity;
    for (const [,row] of col) { bottom = Math.min(bottom,row); top = Math.max(top,row); }
    const until = Math.min(y1,Math.floor(top+border));
    for (let y=Math.max(y0,Math.floor(bottom-border)); y<=until; y++) {
      if (!clip(clip(col,1,y-border,true),1,y+1+border,false).length) continue;
      if (tiles.length >= limit) return;
      tiles.push([zoom,x,y]);
    }
  }
  return tiles.length ? tiles : undefined;
}

export function heightWindow(release: string, bounds: Bounds, outline?: LngLat[]): string[] | undefined {
  if (!/^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}$/.test(release)) return;
  return tileWindow(Z, 1/512, MAX_TILES, bounds, outline)?.map(([z,x,y]) => `/v1/r/${release}/t/elevation/${z}/${x}/${y}`);
}

export const heightBytes = (parts?: HeightTile[]) => parts?.reduce((sum,t) => sum + t.bytes,0) ?? 0;

export function validateHead(url: string, r: Response): HeightTile {
  if (r.status === 204) return { url, bytes: 0, sha256: '' };
  const sha256 = r.headers.get('etag')?.match(/^"sha256-([a-f0-9]{64})"$/)?.[1];
  const bytes = Number(r.headers.get('content-length'));
  if (r.status !== 200 || !sha256 || r.headers.get('content-type')?.split(';')[0] !== 'image/webp' ||
      !Number.isSafeInteger(bytes) || bytes < 1 || bytes > 4*1024*1024) throw Error('Couldn’t verify the elevation tile size.');
  return { url, sha256, bytes };
}

export async function parallel<T>(parts: T[], task: (part: T, signal: AbortSignal) => Promise<void>, signal: AbortSignal) {
  const queue = parts.values();
  const stop = new AbortController();
  const shared = AbortSignal.any([signal, stop.signal]);
  async function next() {
    for (const part of queue) {
      shared.throwIfAborted();
      await task(part,shared);
    }
  }
  const workers = Array.from({ length: Math.min(parts.length,4) },next);
  try { await Promise.all(workers); }
  catch (err) {
    stop.abort();
    // A Cache.put already in progress can't be cancelled. Drain those writes
    // before the next tab or a delete is allowed to take the offline lock.
    await Promise.allSettled(workers);
    throw err;
  }
}

/** The profile reader samples the original z13 WebP pixels. Empty tiles are
 * durable, too, so an offline gap is never converted to a sea-level height. */
export async function measureHeights(urls: string[], signal: AbortSignal) {
  const result: HeightTile[] = [];
  const cache = await caches.has(HEIGHTS) ? await caches.open(HEIGHTS) : undefined;
  await parallel(urls, async (url, stop) => {
    const kept = await cache?.match(url);
    const head = kept ?? await fetch(url, { method: 'HEAD', redirect: 'error', signal: stop });
    result.push(validateHead(url, head));
  }, AbortSignal.any([signal,AbortSignal.timeout(12000)]));
  if (!result.some(t => t.bytes)) throw Error('No elevation tiles here.');
  return result.sort((a,b) => a.url.localeCompare(b.url));
}

export async function keepHeights(todo: HeightTile[], signal: AbortSignal, advanced: (bytes: number) => void) {
  if (!todo.length) return;
  const cache = await caches.open(HEIGHTS);
  await parallel(todo, async (tile, stop) => {
    const { url, bytes, sha256 } = tile;
    if (!bytes) { await cache.put(url,new Response(null,{ status: 204 })); return; }
    const response = await fetch(url, { redirect: 'error', signal: AbortSignal.any([stop,AbortSignal.timeout(20000)]) });
    if (response.status !== 200 || Number(response.headers.get('content-length')) !== bytes) throw Error('Incomplete terrain tile. Resume to try again.');
    const body = await response.arrayBuffer();
    const hash = await crypto.subtle.digest('SHA-256',body);
    const digest = Array.from(new Uint8Array(hash),b => b.toString(16).padStart(2,'0')).join('');
    if (body.byteLength !== bytes || digest !== sha256) throw Error('Elevation data failed verification. Resume to try again.');
    stop.throwIfAborted();
    await cache.put(url, new Response(body, { headers: {
      'content-type': 'image/webp', 'content-length': String(bytes), etag: '"sha256-' + sha256 + '"',
    }}));
    advanced(bytes);
  },signal);
}
