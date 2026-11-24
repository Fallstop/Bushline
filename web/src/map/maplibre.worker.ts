/// <reference lib="webworker" />
// MapLibre's worker, plus what keeps the DOC layers (megabytes of GeoJSON) off the page's thread.

import MapLibreWorker from 'maplibre-gl/dist/maplibre-gl-worker.mjs';
import { DOC_SCHEME } from './docScheme';

type Handler = (mapId: string, params: { request?: { url?: string } }, abort: AbortController) => Promise<{ data?: unknown } | undefined>;
interface Internals { actor?: { messageHandlers?: { [type: string]: Handler | undefined } } }
declare const self: DedicatedWorkerGlobalScope & {
  addProtocol?: (scheme: string, load: (params: { url: string }, abort: AbortController) => Promise<{ data: unknown }>) => void;
  worker?: object;
};

// The module starts itself. Naming its export keeps it in the bundle: the package declares it free of side effects.
const worker: Internals | undefined = self.worker instanceof MapLibreWorker ? self.worker : undefined;

// A blob: URL has "://" in it, which MapLibre's worker takes for a protocol only the page knows:
// it would ask the page to fetch it, and the page would parse the collection and clone it over.
self.addProtocol?.(DOC_SCHEME, async (params, abort) => {
  const res = await fetch(`blob:${self.location.origin}/${params.url.slice(DOC_SCHEME.length + 3)}`, { signal: abort.signal });
  return { data: await res.json() };
});

// MapLibre 6 also sends a collection loaded from a URL back to the page, for `getData` and
// `updateData`, which nothing here calls on DOC's sources. "LD" is its loadData message; this
// reaches into its internals, so if they move the copy is merely made again. (Should the worker
// lose `addProtocol`, the page's own copy of the protocol in symbols.ts serves, slowly.)
const handlers = worker?.actor?.messageHandlers;
const load = handlers?.LD;
if (handlers && load)
  handlers.LD = async (mapId, params, abort) => {
    const result = await load(mapId, params, abort);
    if (result && params.request?.url?.startsWith(`${DOC_SCHEME}://`)) delete result.data;
    return result;
  };
