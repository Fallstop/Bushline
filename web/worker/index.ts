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

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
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
    // Packs are large: ranges pass straight through rather than pulling whole files into the cache.
    const cf: RequestInitCfProperties | undefined = immutable(url.pathname) && !headers.has('range') ? { cacheEverything: true, cacheTtl: 31536000 } : undefined;
    const res = await fetch(upstream, { method: request.method, headers, cf });
    const out = new Response(res.body, res);
    out.headers.set('X-Content-Type-Options', 'nosniff');
    return out;
  },
} satisfies ExportedHandler<Env>;
