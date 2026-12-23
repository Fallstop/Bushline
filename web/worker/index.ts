// Bushline on the web: static assets, plus a same-origin proxy to the tile
// server for the tile API (/v1) and vector Topo packs (/topo). The origin is
// the ORIGIN variable, set at deploy time and never committed.

interface Env {
  ASSETS: Fetcher;
  ORIGIN: string;
}

const FORWARD = ['range', 'if-none-match', 'if-match', 'if-range', 'if-modified-since', 'accept', 'accept-encoding'];

/** Immutable routes (docs/tile-api.md): cached at the edge for a year, keyed by URL. */
const immutable = (path: string) => path.startsWith('/v1/r/') || path.startsWith('/v1/o/') || path.startsWith('/v1/i/');

/** Packs are named by their content, so every byte range of one is immutable too. */
const PACK = /^\/topo\/[^/]+\.(?:tpk|tnk)$/;

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const url = new URL(request.url);
    const proxied = url.pathname.startsWith('/v1/') || url.pathname.startsWith('/topo/');
    if (!proxied) return COMPRESSED.test(url.pathname) ? precompressed(request, url, env) : env.ASSETS.fetch(request);
    if (request.method !== 'GET' && request.method !== 'HEAD') return new Response(null, { status: 405, headers: { Allow: 'GET, HEAD' } });
    if (!env.ORIGIN) return new Response(null, { status: 503 });
    const headers = new Headers();
    for (const h of FORWARD) {
      const v = request.headers.get(h);
      if (v) headers.set(h, v);
    }
    const upstream = new URL(url.pathname + url.search, env.ORIGIN);
    // Conditional reads must reach the origin for validation. The range cache below only
    // represents unconditional reads of the exact, immutable pack URL.
    const direct = request.method === 'GET' && !url.search && PACK.test(url.pathname) &&
      !FORWARD.some(h => h.startsWith('if-') && headers.has(h));
    const range = direct ? headers.get('range')?.match(/^bytes=(\d+)-(\d+)$/) : null;
    if (range) return packRange(url, upstream, headers, range[1], range[2], ctx);
    // Packs are large: other ranges pass straight through rather than pulling whole files into the cache.
    // The tile address service may still be rolling out (404) or temporarily busy (503).
    // An error must not acquire the immutable object's year-long lifetime.
    const cf: RequestInitCfProperties | undefined = !url.search && immutable(url.pathname) && !headers.has('range')
      ? { cacheEverything: true, cacheTtlByStatus: { '200-299': 31536000, '400-599': 0 } } : undefined;
    const res = await fetch(upstream, { method: request.method, headers, cf });
    return withNosniff(res);
  },
} satisfies ExportedHandler<Env>;

/** Build output that scripts/precompress.mjs has left a Brotli copy of, and the type each is served as. */
const COMPRESSED = /^\/assets\/[^/]+\.(js|css|wasm)$/;
const TYPES: { [ext: string]: string } = { js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8', wasm: 'application/wasm' };

/**
 * A hashed asset, as its Brotli copy when the browser takes Brotli and the copy exists: smaller
 * than the edge's own on-the-fly compression. Anything else is served as the asset itself.
 */
async function precompressed(request: Request, url: URL, env: Env): Promise<Response> {
  // Listed, and not as `br;q=0`, which refuses it.
  const accepts = /(^|,)\s*br\s*(;\s*q=(?!0(\.0*)?\s*(,|$))[^,]*)?(,|$)/i.test(request.headers.get('accept-encoding') ?? '');
  if (!accepts || request.headers.has('range') || (request.method !== 'GET' && request.method !== 'HEAD')) return asset(request, env);
  const br = await env.ASSETS.fetch(new Request(`${url.origin}${url.pathname}.br`, { method: request.method, headers: request.headers }));
  // A path with no copy comes back as the app's page (the single-page fallback), not as a 404.
  const missing = (br.status !== 200 && br.status !== 304) || (br.headers.get('content-type') ?? '').startsWith('text/html');
  if (missing) return asset(request, env);
  const headers = new Headers(br.headers);
  headers.set('Content-Type', TYPES[url.pathname.slice(url.pathname.lastIndexOf('.') + 1)]);
  headers.set('Content-Encoding', 'br');
  headers.append('Vary', 'Accept-Encoding');
  // `manual`: the body is already encoded, and must not be encoded again.
  return new Response(br.body, { status: br.status, headers, encodeBody: 'manual' });
}

/**
 * A hashed asset. One this version does not have is a 404 that nothing keeps: the single-page fallback would
 * answer with the app's page, for the browser to keep as that script or module for a year.
 */
async function asset(request: Request, env: Env): Promise<Response> {
  const res = await env.ASSETS.fetch(request);
  if (!(res.headers.get('content-type') ?? '').startsWith('text/html')) return res;
  return new Response(null, { status: 404, headers: { 'Cache-Control': 'no-store' } });
}

function withNosniff(res: Response) {
  const out = new Response(res.body, res);
  out.headers.set('X-Content-Type-Options', 'nosniff');
  return out;
}

/**
 * One byte range of a pack (a vector Topo tile), from this data centre's cache when another
 * visitor has fetched it: the tile server's uplink is slower than the edge, and every visitor
 * to an area asks for the same ranges. The Cache API keeps only whole responses, so each range
 * is stored as its own 200 under a key naming the range, and answered as the 206 it was.
 */
async function packRange(url: URL, upstream: URL, headers: Headers, start: string, end: string, ctx: ExecutionContext): Promise<Response> {
  const cache = caches.default;
  const key = new Request(`${url.origin}${url.pathname}?bytes=${start}-${end}`);
  const hit = await cache.match(key);
  if (hit) {
    const out = new Response(hit.body, { status: 206, headers: hit.headers });
    out.headers.set('Content-Range', hit.headers.get('X-Content-Range') ?? '');
    out.headers.delete('X-Content-Range');
    return out;
  }
  const res = await fetch(upstream, { headers });
  const contentRange = res.headers.get('content-range');
  // Only the exact range asked for is kept; anything else (a 200 for the whole pack, an error) passes through.
  if (res.status !== 206 || !res.body || contentRange?.match(/^bytes (\d+)-(\d+)\/\d+$/)?.slice(1, 3).join('-') !== `${start}-${end}` ||
      (res.headers.has('content-length') && Number(res.headers.get('content-length')) !== Number(end) - Number(start) + 1))
    return withNosniff(res);
  const [toClient, toCache] = res.body.tee();
  const keep = new Headers(res.headers);
  keep.set('X-Content-Range', contentRange);
  keep.set('Cache-Control', 'public, max-age=31536000, immutable');
  keep.set('X-Content-Type-Options', 'nosniff');
  keep.delete('Content-Range');
  ctx.waitUntil(cache.put(key, new Response(toCache, { status: 200, headers: keep })).catch(() => {}));
  const out = new Response(toClient, res);
  out.headers.set('X-Content-Type-Options', 'nosniff');
  return out;
}
