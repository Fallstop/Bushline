/// <reference lib="webworker" />
// Prepares vector Topo tiles: fetches a tile's bytes by range request, then
// decodes and meshes them in WebAssembly, off the page's thread.

import init, { worker_init, worker_prepare } from '../topo/pkg/topo_web.js';

declare const self: DedicatedWorkerGlobalScope;
let ready: Promise<void> | undefined;

self.onmessage = async (e: MessageEvent) => {
  const m = e.data;
  if (m.type === 'init') {
    ready = init({ module_or_path: m.module }).then(() => worker_init(m.head));
    return;
  }
  // What the download cost, for the page's network counters: bytes received
  // and whether a cache (service worker or HTTP) served them.
  let net: { bytes: number; cached: boolean } | undefined;
  try {
    // The download need not wait for the module.
    const response = fetch(m.url, { headers: { Range: `bytes=${m.offset}-${m.offset + m.len - 1}` } });
    await ready;
    const res = await response;
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    let block = new Uint8Array(await res.arrayBuffer());
    // Nothing crossed the network for a response from a cache. Ranges share
    // one URL, so with two in flight this can credit the other one.
    const timing = performance.getEntriesByName(res.url).at(-1) as PerformanceResourceTiming | undefined;
    if (performance.getEntriesByType('resource').length > 200) performance.clearResourceTimings();
    net = { bytes: block.length, cached: timing?.transferSize === 0 };
    // A server that ignores Range sends the whole pack.
    if (res.status === 200) block = block.subarray(m.offset, m.offset + m.len);
    const t0 = performance.now();
    const out = worker_prepare(m.key[0], m.key[1], m.key[2], block);
    console.debug(`tile ${m.key}: ${block.length} B -> ${out.length} B in ${(performance.now() - t0).toFixed(0)} ms`);
    self.postMessage({ key: m.key, data: out, net }, [out.buffer]);
  } catch (err) {
    self.postMessage({ key: m.key, error: String((err as Error)?.message ?? err), net });
  }
};
