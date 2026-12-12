// What vector Topo needs before its layer can be made: the packs' pointers and headers, and the
// compiled renderer. `bootTopo` starts them together and is called as early as the page knows it
// will draw vector Topo (before the map exists); the layer awaits the same promises.

import wasmUrl from '../topo/pkg/topo_web_bg.wasm?url';
import { readArea } from '../offline/catalog';
import { packRange } from './packCache';
import { discardIndex, firstRequest, indexBytes, indexSize, MAX_HEADER } from './packIndex';

/**
 * Topo250 serves the zoomed-out scales and Topo50 the rest, switched by the
 * map's zoom (so the switch falls at the same place on every screen), with a
 * little hysteresis so a pinch at the boundary does not flip back and forth.
 */
export const OVERVIEW_BELOW = 11.1, MAIN_ABOVE = 11.4;
/**
 * The widest view vector Topo draws, ground metres per device pixel (Topo250
 * level 4). Levels 5 and 6 print a band of sea tint across Canterbury along a
 * tile edge; wider views show OpenStreetMap until the pack is fixed.
 */
export const OVERVIEW_MAX_UPP = 640;
export interface TopoPointer {
  url: string;
  bytes: number;
  /** Length of the pack's header, when its publisher says: the first request then asks for exactly that. */
  headBytes?: number;
  headSha256?: string;
  sheets?: number;
  built?: string;
  note?: string;
  minUpp?: number;
  maxUpp?: number;
}

/** A pack ready to open: where it is, and its header. */
export interface PackStart { pointer: TopoPointer; head: Uint8Array }

export interface TopoBoot {
  module: Promise<WebAssembly.Module>;
  /** Topo50. */
  main: Promise<PackStart>;
  /**
   * Topo50's tile workers, told to set themselves up as soon as the module and the header are in:
   * started only when the layer was made, they were still starting when its first frame asked
   * for tiles, and the page then waited on them with nothing to do. The same ones on every call,
   * until `stopTopoWorkers`.
   */
  workers: () => Worker[];
  /**
   * Topo250, or null when none is published (it is optional: the main pack's own overview levels
   * then serve); rejects when it could not be fetched.
   * Its header downloads on the first call: at once for a view that opens on it, else once the
   * main pack's first view is in, so that it does not share a slow link with what is on screen.
   */
  overview: () => Promise<PackStart | null>;
}

/** Fetch once for current packs, twice if the first range of a legacy pack was too short. */
export async function packHead(pointer: TopoPointer): Promise<Uint8Array<ArrayBuffer>> {
  const size = firstRequest(pointer);
  if (!/^\/topo\/[\w.-]+\.tpk$/.test(pointer.url) || !Number.isSafeInteger(pointer.bytes) ||
      !Number.isSafeInteger(size) || size > MAX_HEADER || size < 12) throw new Error('Invalid Topo pack pointer');
  const request = (n: number) => packRange(pointer.url,0,n,AbortSignal.timeout(20000));
  const first = await request(size);
  let n: number;
  try { n = indexSize(pointer,first.bytes); }
  catch (err) {
    if (first.cached) await discardIndex(pointer,first.bytes);
    throw err;
  }
  const full = n <= size ? first : await request(n);
  let head: Uint8Array<ArrayBuffer>;
  try {
    head = await indexBytes(pointer,full.bytes);
    if (head.length !== n) throw Error('Inconsistent Topo header');
  } catch (err) {
    if (full.cached) await discardIndex(pointer,full.bytes);
    throw err;
  }
  // Finish writing before a failed WASM decode could discard the response.
  await Promise.all([full.keep(),full !== first && first.keep()]).catch(() => {});
  return head;
}

/** A pointer: from the request index.html made while the app's code was still downloading, else fetched now. */
export async function pointerOf(name: 'current' | 'topo250', useSelection = true): Promise<TopoPointer | null> {
  const selected = new URLSearchParams(location.search).get('area');
  if (useSelection && selected) {
    const area = await readArea(selected).catch(() => undefined);
    if (area?.complete) return area.packs.find((p) => p.slot === name)?.pointer ?? null;
  }
  const early = await (globalThis as { __topo?: { [name: string]: Promise<TopoPointer | null> | undefined } }).__topo?.[name];
  if (early) return early;
  const res = await fetch(`/topo/${name}.json`, { cache: 'no-cache' });
  if (res.ok) return res.json();
  if (res.status === 404) return null;
  throw new Error(`vector Topo pointer: HTTP ${res.status}`);
}

let boot: TopoBoot | undefined;
let tileWorkers: Worker[] | undefined;
const stopped = new WeakSet<Worker>();

/** A worker may fail before the layer attaches, e.g. during a slow module load. */
export function tileWorker() {
  const worker = new Worker(new URL('./topo.worker.ts', import.meta.url), { type: 'module' });
  const failed = (e: Event) => {
    e.preventDefault();
    stopped.add(worker);
  };
  worker.addEventListener('error',failed);
  worker.addEventListener('messageerror',failed);
  return worker;
}

export function watchWorker(w: Worker, fail: () => void, signal: AbortSignal) {
  if (stopped.has(w)) return fail();
  w.addEventListener('error', fail, {signal});
  w.addEventListener('messageerror', fail, {signal});
}

/** A failed early pointer, header or compile must not poison the next attempt. */
export function resetTopoBoot() {
  stopTopoWorkers();
  boot = undefined;
  delete (globalThis as {__topo?: unknown}).__topo;
}

/**
 * Stop the tile workers: the layer failed, or the page left vector Topo before making it (each
 * idle worker holds an instance of the renderer). A layer made later starts new ones.
 */
export function stopTopoWorkers() {
  tileWorkers?.forEach((w) => w.terminate());
  tileWorkers = undefined;
}

/** Start (once) everything the layer waits for. `overviewFirst`: the view opens on Topo250. */
export function bootTopo(overviewFirst = false): TopoBoot {
  if (boot) return boot;
  // The module compiles while the pointers and the header download.
  const module = WebAssembly.compileStreaming(fetch(wasmUrl));
  const main = pointerOf('current').then(async (pointer) => {
    if (!pointer) throw new Error('vector Topo pointer: HTTP 404');
    return { pointer, head: await packHead(pointer) };
  });
  const overviewPointer = pointerOf('topo250');
  let overviewStart: Promise<PackStart | null> | undefined;
  const overview = () => (overviewStart ??= overviewPointer.then(async (pointer) => (pointer ? { pointer, head: await packHead(pointer) } : null)));
  for (const p of [module, main, overviewPointer]) p.catch(() => {});
  if (overviewFirst) overview().catch(() => {});
  const workers = () =>
    (tileWorkers ??= (() => {
      const count = Math.max(2, Math.min(4, (navigator.hardwareConcurrency || 4) - 1));
      const made = Array.from({ length: count }, tileWorker);
      // Without a module or a header there is no layer, and nothing for them to do.
      Promise.all([module, main]).then(
        ([m, { head }]) => made.forEach((w) => w.postMessage({ type: 'init', module: m, head })),
        () => tileWorkers === made && stopTopoWorkers(),
      );
      return made;
    })());
  workers();
  return (boot = { module, main, workers, overview });
}
