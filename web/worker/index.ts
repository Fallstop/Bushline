// Bushline on the web: static assets, plus a same-origin proxy to the tile
// server for the tile API (/v1) and vector Topo packs (/topo). The origin is
// the ORIGIN variable, set at deploy time and never committed.

interface Env {
  ASSETS: Fetcher;
  ORIGIN: string;
}

const FORWARD = ['range', 'if-none-match', 'if-match', 'if-range', 'if-modified-since', 'accept', 'accept-encoding'];

/** Immutable routes (docs/tile-api.md): cached at the edge for a year, keyed by URL. */
const immutable = (path: string) => path.startsWith('/v1/r/') || path.startsWith('/v1/o/');

/** Packs are named by their content, so every byte range of one is immutable too. */
const PACK = /^\/topo\/[^/]+\.tpk$/;

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const url = new URL(request.url);
    const proxied = url.pathname.startsWith('/v1/') || url.pathname.startsWith('/topo/');
    if (!proxied) return env.ASSETS.fetch(request);
    if (request.method !== 'GET' && request.method !== 'HEAD') return new Response(null, { status: 405, headers: { Allow: 'GET, HEAD' } });
    if (!env.ORIGIN) return new Response(null, { status: 503 });
    const headers = new Headers();
    for (const h of FORWARD) {
      const v = request.headers.get(h);
      if (v) headers.set(h, v);
    }
    const upstream = new URL(url.pathname + url.search, env.ORIGIN);
    const range = request.method === 'GET' && PACK.test(url.pathname) && !headers.has('if-range') ? headers.get('range')?.match(/^bytes=(\d+)-(\d+)$/) : null;
    if (range) return packRange(url, upstream, headers, range[1], range[2], ctx);
    // Packs are large: other ranges pass straight through rather than pulling whole files into the cache.
    const cf: RequestInitCfProperties | undefined = immutable(url.pathname) && !headers.has('range') ? { cacheEverything: true, cacheTtl: 31536000 } : undefined;
    const res = await fetch(upstream, { method: request.method, headers, cf });
    return withNosniff(res);
  },
} satisfies ExportedHandler<Env>;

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
  if (res.status !== 206 || !res.body || contentRange?.match(/^bytes (\d+)-(\d+)\//)?.slice(1, 3).join('-') !== `${start}-${end}`) return withNosniff(res);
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
