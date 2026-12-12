/// <reference lib="webworker" />
import { HEIGHTS } from '../offline/elevation';
import { terrainPixels } from '../lib/terrainPixels';
import { samples, fill, type Survey } from './terrain';
import type { LngLat } from '../lib/geo';

declare const self: DedicatedWorkerGlobalScope;
export interface Request { lines: LngLat[][]; url: string; zoom: number; size: number; survey?: Survey }

async function read(url: string, size: number) {
  // This worker runs only for a requested profile. Normal map tile traffic
  // keeps its direct fetch path, including for people without saved maps.
  const local = typeof caches !== 'undefined' ? await caches.match(url,{ cacheName: HEIGHTS }).catch(() => undefined) : undefined;
  const res = local ?? await fetch(url, { signal: AbortSignal.timeout(12000) });
  if (res.status === 204) return null;
  if (!res.ok) throw Error('Height tile unavailable');
  return (await terrainPixels(await res.blob(), size)).data;
}

self.onmessage = async ({ data }: MessageEvent<Request>) => {
  try {
    const { lines, zoom, size, url } = data;
    const p = samples(lines, zoom, size);
    const tiles: string[] = [];
    const missing = await fill(p, zoom, size, (x,y) => {
      return read(url.replace('{z}', String(zoom)).replace('{x}', String(x)).replace('{y}', String(y)), size);
    }, (done,total) => self.postMessage({ done, total }), data.survey, (x, y) => tiles.push(x + '/' + y));
    self.postMessage({ profile: p, missing, tiles }, Object.values(p).map(a => a.buffer));
  } catch (e) { self.postMessage({ error: e instanceof Error ? e.message : 'Elevation unavailable.' }); }
};
