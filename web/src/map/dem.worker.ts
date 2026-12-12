/// <reference lib="webworker" />
// Fetches elevation tiles and fills their no-data pixels (see registerDemFill
// in symbols.ts), off the page's thread.

declare const self: DedicatedWorkerGlobalScope;
import { HEIGHTS } from '../offline/elevation';
import { fillSea, terrainPixels } from '../lib/terrainPixels';

const inflight = new Map<number, AbortController>();

async function fill(url: string, signal: AbortSignal, saved = false): Promise<ImageBitmap> {
  const hit = saved ? await caches.match(url,{ cacheName:HEIGHTS }).catch(() => undefined) : undefined;
  const res = hit ?? await fetch(url, { signal });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const img = res.status === 204 ? new ImageData(512,512) : await terrainPixels(await res.blob(), 512);
  fillSea(img.data);
  return createImageBitmap(img);
}

self.onmessage = async (e: MessageEvent<{ id: number; url?: string; saved?: boolean; abort?: true }>) => {
  const { id, url, abort } = e.data;
  if (abort) return void inflight.get(id)?.abort();
  const ctl = new AbortController();
  inflight.set(id, ctl);
  try {
    const data = await fill(url!, ctl.signal, e.data.saved);
    self.postMessage({ id, data }, [data]);
  } catch (err) {
    self.postMessage({ id, error: String((err as Error)?.message ?? err) });
  } finally {
    inflight.delete(id);
  }
};
