// A visit keeps the mutable pointers. An explicit offline map also pins a verified
// app build, layer metadata and the search datasets. Immutable tile traffic stays
// on the direct browser path. Vector range caching lives in map/packCache.ts.
const SHELL = 'bushline-field-v1';
const CACHE = 'bushline-pointers-v1';
const POINTERS = new Set(['/v1/release', '/topo/current.json', '/topo/topo250.json', '/topo/network.json']);

self.addEventListener('install', (e) => {
  self.skipWaiting();
  // The visit that registered this worker went around it, so copy what it would have kept.
  const keep = caches.open(CACHE).then((c) => Promise.all(['/', ...[...POINTERS].filter((p) => p !== '/topo/network.json')].map((k) => c.add(new Request(k, { cache: 'no-cache' })).catch(() => {}))));
  const direct = ['/v1/r/*/t/*', '/v1/o/*.avif', '/v1/o/*.pmtiles', '/topo/*.tpk', '/topo/*.tnk'].map((p) => ({ urlPattern: p }));
  const routes = e.addRoutes?.([{ condition: { or: direct }, source: 'network' }]).catch(() => {});
  e.waitUntil(Promise.all([keep, routes]));
});

self.addEventListener('activate', (e) => {
  e.waitUntil(
    Promise.all([
      self.registration.navigationPreload?.enable(),
      caches.keys().then((keys) => Promise.all(keys.filter((k) => k.startsWith('bushline-pointers-') && k !== CACHE).map((k) => caches.delete(k)))),
    ]).then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  // Licence links and the site's pages are documents of their own. A shared ?doc= link opens the map.
  if (/^\/(licences\/|(download|privacy)$)/.test(url.pathname)) e.respondWith(withOfflineCopy(e.request, e.preloadResponse));
  else if (e.request.mode === 'navigate') e.respondWith(networkFirst(e, '/'));
  else if (POINTERS.has(url.pathname)) e.respondWith(networkFirst(e, url.pathname));
  else if (/^\/(assets\/|glyphs\/|manifest\.webmanifest|icon(?:\.svg|-(?:192|512)\.png)|field-assets\.json)/.test(url.pathname) ||
    (/^\/v1\/(o|r)\//.test(url.pathname) && /\.(json|gz|zst)$/.test(url.pathname))) {
    e.respondWith(withOfflineCopy(e.request));
  }
});

async function withOfflineCopy(request, preload) {
  // Build assets use content fingerprints. The server also promises immutable
  // records under release and object URLs. Read verified pins without hitting
  // the network again, even on a browser reporting an intermittent connection.
  const path = new URL(request.url).pathname;
  const immutable = /^\/(assets\/|v1\/(r|o)\/)/.test(path);
  const saved = () => caches.match(request, { cacheName: SHELL }).catch(() => undefined);
  if (!preload && (!self.navigator.onLine || (immutable && request.cache !== 'reload'))) {
    const kept = await saved();
    if (kept) return kept;
  }
  try {
    const response = (preload && (await preload)) || (await fetch(request));
    if (response.ok) return response;
    return (await saved()) || response;
  } catch (err) {
    const kept = await saved();
    if (kept) return kept;
    throw err;
  }
}

function networkFirst(e, key) {
  const kept = caches.match(key, { cacheName: SHELL }).catch(() => undefined);
  const fallback = async () => (await kept) || caches.match(key, { cacheName: CACHE }).catch(() => undefined);
  const navigation = e.request.mode === 'navigate';
  const update = async () => {
    if (!self.navigator.onLine) {
      const hit = await kept;
      if (hit) return { response: hit };
    }
    try {
      const res = (navigation && (await e.preloadResponse)) || (await fetch(e.request));
      const type = res.headers.get('content-type') || '';
      if (!res.ok || res.redirected || !type.includes(navigation ? 'text/html' : 'application/json')) {
        return { response: (await fallback()) || res };
      }
      return { response: res, copy: res.clone() };
    } catch (err) {
      const hit = await fallback();
      if (hit) return { response: hit };
      throw err;
    }
  };
  // A connected network can hang indefinitely outside mobile coverage. Only
  // a deliberate offline save has a complete app behind its release pointer.
  const result = update();
  e.waitUntil(result.then(async ({ copy }) => {
    if (copy) await (await caches.open(CACHE)).put(key,copy);
  }).catch(() => {}));
  const live = result.then(({ response }) => response);
  let timer;
  const deadline = new Promise(resolve => { timer = setTimeout(resolve, 1500); });
  const backup = deadline.then(() => kept).then(hit => hit || live);
  return Promise.race([live, backup]).finally(() => clearTimeout(timer));
}
