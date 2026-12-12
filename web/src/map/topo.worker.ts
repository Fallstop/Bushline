/// <reference lib="webworker" />
// Prepares vector Topo tiles: fetches a tile's bytes by range request (or takes
// them from the cache a visit keeps), then decodes and meshes them in WebAssembly,
// off the page's thread.

import init, { worker_init, worker_prepare } from '../topo/pkg/topo_web.js';
import { packRange } from './packCache';

declare const self: DedicatedWorkerGlobalScope;
let ready: Promise<void> | undefined;

self.onmessage = async (e: MessageEvent) => {
  const m = e.data;
  if (m.type === 'init') {
    ready = init({ module_or_path: m.module }).then(() => worker_init(m.head));
    ready.catch(() => {});
    return;
  }
  // What the download cost, for the page's network counters: bytes received
  // and whether the cache served them.
  let net: { bytes: number; cached: boolean } | undefined;
  try {
    // The download need not wait for the module.
    const download = packRange(m.url, m.offset, m.offset + m.len, AbortSignal.timeout(30000));
    download.catch(() => {});
    await ready;
    const range = await download;
    const block = range.bytes;
    net = { bytes: block.length, cached:range.cached };
    const t0 = performance.now();
    const out = range.decode(bytes => worker_prepare(m.key[0], m.key[1], m.key[2], bytes));
    console.debug(`tile ${m.key}: ${block.length} B -> ${out.length} B in ${(performance.now() - t0).toFixed(0)} ms`);
    self.postMessage({ key: m.key, data: out, net }, [out.buffer]);
  } catch (err) {
    self.postMessage({ key: m.key, error: String((err as Error)?.message ?? err), net });
  }
};
