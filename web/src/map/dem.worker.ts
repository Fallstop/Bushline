/// <reference lib="webworker" />
// Fetches elevation tiles and fills their no-data pixels (see registerDemFill
// in symbols.ts), off the page's thread.

declare const self: DedicatedWorkerGlobalScope;
export {};

const inflight = new Map<number, AbortController>();

async function fill(url: string, signal: AbortSignal): Promise<ImageBitmap> {
  const res = await fetch(url, { signal });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  let img: ImageData;
  if (res.status === 204) {
    // No data anywhere in the tile: all of it is the no-data value.
    img = new ImageData(512, 512);
  } else {
    const bitmap = await createImageBitmap(await res.blob(), { premultiplyAlpha: 'none', colorSpaceConversion: 'none' });
    const c = new OffscreenCanvas(bitmap.width, bitmap.height);
    const g = c.getContext('2d', { willReadFrequently: true })!;
    g.drawImage(bitmap, 0, 0);
    bitmap.close();
    img = g.getImageData(0, 0, c.width, c.height);
  }
  const px = img.data;
  // 0 m in the mapbox encoding: (0 + 10000) / 0.1 = 100000 = 1·65536 + 134·256 + 160.
  for (let i = 0; i < px.length; i += 4) {
    if (px[i + 3] === 0) {
      px[i] = 1; px[i + 1] = 134; px[i + 2] = 160; px[i + 3] = 255;
    }
  }
  return createImageBitmap(img);
}

self.onmessage = async (e: MessageEvent<{ id: number; url?: string; abort?: true }>) => {
  const { id, url, abort } = e.data;
  if (abort) return void inflight.get(id)?.abort();
  const ctl = new AbortController();
  inflight.set(id, ctl);
  try {
    const data = await fill(url!, ctl.signal);
    self.postMessage({ id, data }, [data]);
  } catch (err) {
    self.postMessage({ id, error: String((err as Error)?.message ?? err) });
  } finally {
    inflight.delete(id);
  }
};
