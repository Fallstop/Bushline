/// <reference lib="webworker" />
// Prepares vector Topo tiles: fetches a tile's bytes by range request (or takes
// them from the cache a visit keeps), then decodes and meshes them in WebAssembly,
// off the page's thread.

import init, { worker_init, worker_prepare } from '../topo/pkg/topo_web.js';
import { deferred } from '../lib/deferred';
import { packRange } from './packCache';
import { lead } from './topoLead';

declare const self: DedicatedWorkerGlobalScope;
// The module, the packs and the first orders come by different ways, in any order.
const ready = deferred<unknown>(), packs = [deferred<void>(), deferred<void>()];

const module = (m: WebAssembly.Module) => ready.resolve(init({ module_or_path: m }));
const pack = (slot: number, head: Uint8Array) => packs[slot].resolve(ready.promise.then(() => worker_init(head, slot)));

async function work(m: any) {
  switch (m.type) {
    case 'lead': return lead(m, work);
    // The lead worker's messages come by this port.
    case 'crew': m.port.onmessage = (e: MessageEvent) => work(e.data); return;
    case 'module': return module(m.module);
    // `slot` is 1 for a second pack, which only a module that serves two is given.
    case 'pack': return pack(m.slot, m.head);
    case 'init':
      module(m.module);
      return pack(0, m.head);
  }
  // What the download cost, for the page's network counters: bytes received
  // and whether the cache served them.
  let net: { bytes: number; cached: boolean } | undefined;
  try {
    // The download need not wait for the module.
    const download = packRange(m.url, m.offset, m.offset + m.len, AbortSignal.timeout(30000));
    download.catch(() => {});
    await packs[m.slot ?? 0].promise;
    const range = await download;
    const block = range.bytes;
    net = { bytes: block.length, cached:range.cached };
    const t0 = performance.now();
    const out = range.decode(bytes => worker_prepare(m.key[0], m.key[1], m.key[2], bytes, m.slot));
    console.debug(`tile ${m.key}: ${block.length} B -> ${out.length} B in ${(performance.now() - t0).toFixed(0)} ms`);
    self.postMessage({ key: m.key, data: out, net, slot: m.slot }, [out.buffer]);
  } catch (err) {
    self.postMessage({ key: m.key, error: String((err as Error)?.message ?? err), net, slot: m.slot });
  }
}

self.onmessage = (e) => work(e.data);
