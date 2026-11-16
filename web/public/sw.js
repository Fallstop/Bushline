// Lets Bushline start without a connection on a return visit, and keeps the
// vector Topo tiles it has seen. The page and the two mutable pointers (the
// tile API release, the vector Topo pack) come through here: network first,
// the last good copy when offline. Byte ranges of the pack (its tiles) are
// kept in a cache of their own. Everything else is immutable and
// content-addressed, which the HTTP cache already keeps, so it is routed
// straight to the network without waking this worker.

const CACHE = 'bushline-pointers-v1';
const POINTERS = new Set(['/v1/release', '/topo/current.json']);
/** Pack ranges, one cache per pack; at most this many ranges (vector tiles average about 200 KB). */
const PACKS = 'bushline-pack-';
const PACK_RANGES = 400;
const PACK = /^\/topo\/([^/]+\.tpk)$/;

self.addEventListener('install', (e) => {
  self.skipWaiting();
  // The visit that registered this worker went around it, so copy what it would have kept.
  const keep = caches.open(CACHE).then((c) => Promise.all(['/', ...POINTERS].map((k) => c.add(new Request(k, { cache: 'no-cache' })).catch(() => {}))));
  const direct = ['/assets/*', '/glyphs/*', '/v1/r/*', '/v1/o/*', '/icon.svg'].map((p) => ({ urlPattern: p }));
  const routes = e.addRoutes?.([{ condition: { or: direct }, source: 'network' }]).catch(() => {});
  e.waitUntil(Promise.all([keep, routes]));
});

self.addEventListener('activate', (e) => {
  e.waitUntil(
    Promise.all([
      self.registration.navigationPreload?.enable(),
      caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== CACHE && !k.startsWith(PACKS)).map((k) => caches.delete(k)))),
    ]).then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  // Every page is the one app; a shared ?doc= link opens it like any other.
  if (e.request.mode === 'navigate') e.respondWith(networkFirst(e, '/'));
  else if (POINTERS.has(url.pathname)) e.respondWith(networkFirst(e, url.pathname));
  else {
    const pack = url.pathname.match(PACK)?.[1];
    const range = pack && e.request.headers.get('range')?.match(/^bytes=(\d+)-(\d+)$/);
    if (range) e.respondWith(packRange(e, pack, range[1], range[2]));
  }
});

async function networkFirst(e, key) {
  try {
    const res = (e.request.mode === 'navigate' && (await e.preloadResponse)) || (await fetch(e.request));
    if (res.ok) {
      const copy = res.clone();
      e.waitUntil(caches.open(CACHE).then((c) => c.put(key, copy)));
    }
    return res;
  } catch (err) {
    const hit = await caches.open(CACHE).then((c) => c.match(key));
    if (hit) return hit;
    throw err;
  }
}

/**
 * A tile's byte range of a pack. Chrome's HTTP cache keeps ranges of one URL in a single entry
 * that one request writes at a time, so the tiles of a view, fetched together, were never kept
 * and every visit downloaded them again. Here each range is its own entry, stored as a 200 under
 * a key naming the range and answered as the 206 it was.
 */
async function packRange(e, pack, start, end) {
  const cache = await caches.open(PACKS + pack);
  const key = `${new URL(e.request.url).pathname}?bytes=${start}-${end}`;
  const hit = await cache.match(key);
  if (hit) {
    const headers = new Headers(hit.headers);
    headers.set('Content-Range', headers.get('X-Content-Range') ?? '');
    headers.delete('X-Content-Range');
    return new Response(hit.body, { status: 206, headers });
  }
  // Kept here, so not in the HTTP cache as well.
  const res = await fetch(new Request(e.request, { cache: 'no-store' }));
  const got = res.headers.get('content-range')?.match(/^bytes (\d+)-(\d+)\//);
  if (res.status === 206 && got && got[1] === start && got[2] === end) {
    const headers = new Headers(res.headers);
    headers.set('X-Content-Range', res.headers.get('content-range'));
    headers.delete('Content-Range');
    const copy = res.clone();
    e.waitUntil(copy.arrayBuffer().then((body) => cache.put(key, new Response(body, { status: 200, headers }))).then(() => trim(pack)).catch(() => {}));
  }
  return res;
}

let stored = 0;
/** Drops other packs' caches, and this pack's oldest ranges past the limit; checked every 25 stores. */
async function trim(pack) {
  if (stored++ % 25) return;
  const names = await caches.keys();
  await Promise.all(names.filter((n) => n.startsWith(PACKS) && n !== PACKS + pack).map((n) => caches.delete(n)));
  const cache = await caches.open(PACKS + pack);
  const keys = await cache.keys();
  await Promise.all(keys.slice(0, Math.max(0, keys.length - PACK_RANGES)).map((k) => cache.delete(k)));
}
