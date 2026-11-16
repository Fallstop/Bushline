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
  try {
    // The download need not wait for the module.
    const response = fetch(m.url, { headers: { Range: `bytes=${m.offset}-${m.offset + m.len - 1}` } });
    await ready;
    const res = await response;
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    let block = new Uint8Array(await res.arrayBuffer());
    // A server that ignores Range sends the whole pack.
    if (res.status === 200) block = block.subarray(m.offset, m.offset + m.len);
    const t0 = performance.now();
    const out = worker_prepare(m.key[0], m.key[1], m.key[2], block);
    console.debug(`tile ${m.key}: ${block.length} B -> ${out.length} B in ${(performance.now() - t0).toFixed(0)} ms`);
    self.postMessage({ key: m.key, data: out }, [out.buffer]);
  } catch (err) {
    self.postMessage({ key: m.key, error: String((err as Error)?.message ?? err) });
  }
};
