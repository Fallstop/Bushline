// Byte ranges of a vector Topo pack (its header and tiles), kept in the Cache API by whoever
// fetches them: the page for headers, topo.worker.ts for tiles. Chrome's HTTP cache keeps the
// ranges of one URL in a single entry that one request writes at a time, so the tiles of a view,
// fetched together, were never kept. A pack is named by its content, so a range never changes.
//
// The service worker used to do this, which left the first visit's tiles (fetched before it took
// control) to be downloaded again on the second, and put a hop through it on every tile after.

import { discardIfSame } from './packIndex';
import { areas, packName, pinned, rangeKey } from '../offline/catalog';

const PACKS = 'bushline-pack-';
/** Ranges kept per pack (vector tiles average about 80 KB), and how many stores pass between checks. */
const PACK_RANGES = 400, TRIM_EVERY = 25;


/** The pack's cache, or null where there is none to use (an insecure context, storage blocked). */
async function open(url: string): Promise<Cache | null> {
  try {
    return await caches.open(packName(url));
  } catch {
    return null;
  }
}

let stored = 0;

/** Only bytes a decoder has accepted enter the ordinary cache. If a stored
 * response is the right length but fails decoding, release it for repair. */
export interface PackBlock {
  bytes: Uint8Array<ArrayBuffer>;
  cached: boolean;
  decode<T>(read: (bytes: Uint8Array<ArrayBuffer>) => T): T;
  keep(): Promise<void>;
}

/** Bytes from start (inclusive) to end (exclusive). Decoding is synchronous
 * so that a worker can start a fetch while its WASM module is still loading. */
export async function packRange(url: string, start: number, end: number, signal?: AbortSignal): Promise<PackBlock> {
  if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || end <= start) throw new Error('Invalid pack range');
  const cache = await open(url);
  const key = rangeKey(new URL(url, location.href).pathname, start,end);
  const held = await cache?.match(key).then(hit => hit?.arrayBuffer()).catch(() => undefined);
  const cached = held?.byteLength === end-start;
  // Offline the renderer may probe other levels. Only consult local storage.
  if (!cached && globalThis.navigator?.onLine === false) throw new Error('Topo range not saved');
  const bytes = cached ? new Uint8Array(held!) : await rangeBytes(url,start,end,signal,!!cache);
  if (bytes.length !== end-start) throw Error('Short pack range');
  async function keep() {
    if (cache && !cached) {
      await storeRange(cache,key,bytes);
      if (++stored % TRIM_EVERY === 0) await trim(cache,packName(url));
    }
  }
  return { bytes,cached,keep,decode(read) {
    let result;
    try { result = read(bytes); }
    catch (error) {
      if (cache && cached) void discardIfSame(cache,key,bytes).catch(() => {});
      throw error;
    }
    if (cache && !cached) void keep().catch(() => {});
    return result;
  }};
}

export function storeRange(cache: Cache, key: string, bytes: Uint8Array<ArrayBuffer>) {
  return cache.put(key, new Response(bytes, { headers: {
    'Content-Type': 'application/octet-stream', 'Content-Length': String(bytes.length),
  } }));
}

export async function rangeBytes(url: string, start: number, end: number, signal?: AbortSignal, cache = true) {
  const res = await fetch(url, { signal, headers: { Range: `bytes=${start}-${end - 1}` }, cache: cache ? 'no-store' : 'default' });
  if (!res.ok) throw new Error(`${url}: HTTP ${res.status}`);
  // A lost Range header must never buffer the national pack in the browser.
  const got = res.headers.get('content-range')?.match(/^bytes (\d+)-(\d+)\/(?:\d+|\*)$/);
  const full = res.status === 200 && Number(res.headers.get('content-length')) > 0 &&
    Number(res.headers.get('content-length')) <= 16 * 1024 * 1024;
  if (!full && (res.status !== 206 || !got || +got[1] !== start || +got[2] >= end)) {
    await res.body?.cancel();
    throw new Error(`Unexpected byte range for ${url}`);
  }
  const bytes = new Uint8Array(await res.arrayBuffer());
  if (full) return bytes.subarray(start, end);
  if (!got || bytes.byteLength !== +got[2] - start + 1) throw new Error(`Short pack range for ${url}`);
  return bytes;
}

/** Drops the pack's oldest tiles past the limit. Its header (the range from byte 0) stays: without it no tile is any use. */
async function trim(cache: Cache, name: string) {
  const tiles = (await cache.keys()).filter((k) => !k.url.includes('?bytes=0-'));
  if (tiles.length <= PACK_RANGES) return;
  const kept = pinned(await areas(),name);
  const ordinary = kept.size ? tiles.filter((t) => {
    const u = new URL(t.url);
    return !kept.has(u.pathname+u.search);
  }) : tiles;
  await Promise.all(ordinary.slice(0, Math.max(0, ordinary.length - PACK_RANGES)).map((k) => cache.delete(k)));
}

/** Drops the caches of packs other than the ones now published at `urls`. */
export async function keepOnlyPacks(urls: string[], suffix: '.tpk' | '.tnk' = '.tpk') {
  try {
    const keep = new Set(urls.map(packName));
    const names = await caches.keys();
    if (suffix === '.tpk' && names.some((n) => n.startsWith(PACKS) && n.endsWith(suffix) && !keep.has(n))) {
      for (const area of await areas()) for (const pack of area.packs) keep.add(packName(pack.pointer.url));
    }
    await Promise.all(names.filter((n) => n.startsWith(PACKS) && n.endsWith(suffix) && !keep.has(n)).map((n) => caches.delete(n)));
  } catch {
    // No cache storage here: nothing to drop.
  }
}
