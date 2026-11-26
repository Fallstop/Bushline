// Lets Bushline start without a connection on a return visit. The page and
// the mutable pointers (the tile API release, the two vector Topo packs) come
// through here: network first, the last good copy when offline. Everything
// else is routed straight to the network without waking this worker: the
// assets and tiles are immutable and content-addressed, which the HTTP cache
// keeps, and the page keeps the byte ranges of the vector packs itself
// (src/map/packCache.ts, in caches named bushline-pack-*).

const CACHE = 'bushline-pointers-v1';
const POINTERS = new Set(['/v1/release', '/topo/current.json', '/topo/topo250.json']);
const PACKS = 'bushline-pack-';
/** The data worker's copy of the live DOC alerts (src/lib/guideIndex.ts). */
const LIVE = 'bushline-live-alerts';

self.addEventListener('install', (e) => {
  self.skipWaiting();
  // The visit that registered this worker went around it, so copy what it would have kept.
  const keep = caches.open(CACHE).then((c) => Promise.all(['/', ...POINTERS].map((k) => c.add(new Request(k, { cache: 'no-cache' })).catch(() => {}))));
  const direct = ['/assets/*', '/glyphs/*', '/v1/r/*', '/v1/o/*', '/topo/*.tpk', '/icon.svg'].map((p) => ({ urlPattern: p }));
  const routes = e.addRoutes?.([{ condition: { or: direct }, source: 'network' }]).catch(() => {});
  e.waitUntil(Promise.all([keep, routes]));
});

self.addEventListener('activate', (e) => {
  e.waitUntil(
    Promise.all([
      self.registration.navigationPreload?.enable(),
      caches.keys().then((keys) => Promise.all(keys.filter((k) => k !== CACHE && k !== LIVE && !k.startsWith(PACKS)).map((k) => caches.delete(k)))),
    ]).then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  // Every page is the one app; a shared ?doc= link opens it like any other.
  if (e.request.mode === 'navigate') e.respondWith(networkFirst(e, '/'));
  else if (POINTERS.has(url.pathname)) e.respondWith(networkFirst(e, url.pathname));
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
