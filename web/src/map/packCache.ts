// Byte ranges of a vector Topo pack (its header and tiles), kept in the Cache API by whoever
// fetches them: the page for headers, topo.worker.ts for tiles. Chrome's HTTP cache keeps the
// ranges of one URL in a single entry that one request writes at a time, so the tiles of a view,
// fetched together, were never kept. A pack is named by its content, so a range never changes.
//
// The service worker used to do this, which left the first visit's tiles (fetched before it took
// control) to be downloaded again on the second, and put a hop through it on every tile after.

const PACKS = 'bushline-pack-';
/** Ranges kept per pack (vector tiles average about 80 KB), and how many stores pass between checks. */
const PACK_RANGES = 400, TRIM_EVERY = 25;

const nameOf = (url: string) => PACKS + url.slice(url.lastIndexOf('/') + 1);

/** The pack's cache, or null where there is none to use (an insecure context, storage blocked). */
async function open(url: string): Promise<Cache | null> {
  try {
    return await caches.open(nameOf(url));
  } catch {
    return null;
  }
}

let stored = 0;

/** Bytes `start` to `end` (exclusive) of the pack at `url`, and whether the cache had them. */
export async function packRange(url: string, start: number, end: number): Promise<{ bytes: Uint8Array; cached: boolean }> {
  const cache = await open(url);
  // The key the service worker stored ranges under, so what a visitor already holds still serves.
  const key = `${new URL(url, location.href).pathname}?bytes=${start}-${end - 1}`;
  const held = await cache
    ?.match(key)
    .then((hit) => hit?.arrayBuffer())
    .catch(() => undefined);
  if (held) return { bytes: new Uint8Array(held), cached: true };
  // Kept here, so not in the HTTP cache as well.
  const res = await fetch(url, { headers: { Range: `bytes=${start}-${end - 1}` }, cache: cache ? 'no-store' : 'default' });
  if (!res.ok) throw new Error(`${url}: HTTP ${res.status}`);
  const bytes = new Uint8Array(await res.arrayBuffer());
  // A server that ignores Range sends the whole pack: used, never kept.
  if (res.status !== 206) return { bytes: bytes.subarray(start, end), cached: false };
  const got = res.headers.get('content-range')?.match(/^bytes (\d+)-(\d+)\//);
  // A range past the end of the pack comes back short; only the range asked for is kept.
  if (cache && got && +got[1] === start && +got[2] === end - 1) {
    const body = new Response(bytes, { headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': String(bytes.length) } });
    void cache
      .put(key, body)
      .then(() => (++stored % TRIM_EVERY ? undefined : trim(cache)))
      .catch(() => {});
  }
  return { bytes, cached: false };
}

/** Drops the pack's oldest tiles past the limit. Its header (the range from byte 0) stays: without it no tile is any use. */
async function trim(cache: Cache) {
  const tiles = (await cache.keys()).filter((k) => !k.url.includes('?bytes=0-'));
  await Promise.all(tiles.slice(0, Math.max(0, tiles.length - PACK_RANGES)).map((k) => cache.delete(k)));
}

/** Drops the caches of packs other than the ones now published at `urls`. */
export async function keepOnlyPacks(urls: string[]) {
  try {
    const keep = new Set(urls.map(nameOf));
    const names = await caches.keys();
    await Promise.all(names.filter((n) => n.startsWith(PACKS) && !keep.has(n)).map((n) => caches.delete(n)));
  } catch {
    // No cache storage here: nothing to drop.
  }
}
