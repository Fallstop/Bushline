// What vector Topo needs before its layer can be made: the packs' pointers and headers, and the
// compiled renderer. `bootTopo` starts them together and is called as early as the page knows it
// will draw vector Topo (before the map exists); the layer awaits the same promises.

import wasmUrl from '../topo/pkg/topo_web_bg.wasm?url';
import { deferred } from '../lib/deferred';
import { readArea } from '../offline/catalog';
import type { TopoLayer } from '../topo/pkg/topo_web.js';
import workerUrl from './topo.worker.ts?worker&url';
import { startCrew, type Crew } from './topoCrew';
import type { LeadReport } from './topoLead';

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
/** How long a view that needs the overview pack waits for it before it does without. */
const OVERVIEW_PATIENCE_MS = 8000;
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

/** A layer made before the map (topoAhead.ts), and whether it has the overview pack. */
export interface TopoAhead { layer: TopoLayer; overview: boolean }

export interface TopoBoot {
  module: Promise<WebAssembly.Module>;
  /** Topo50. */
  main: Promise<PackStart>;
  /** The tile workers, at work since index.html if it knew the page would open on vector Topo. */
  crew: Crew;
  /**
   * Topo250, or null when none is published (it is optional: the main pack's own overview levels
   * then serve); rejects when it could not be fetched.
   * Its header downloads on the first call: at once for a view that opens on it, else once the
   * main pack's first view is in, so that it does not share a slow link with what is on screen.
   */
  overview: () => Promise<PackStart | null>;
  /** Settles a while after `overview` was first called, whatever became of it. */
  overviewLate: Promise<void>;
  /**
   * Whether the lead worker has ordered the first view's tiles from the others. It waits for the
   * packs of that view, so without Topo250 a view on it never settles this.
   */
  ordered: Promise<boolean>;
  /** From a renderer module that can: a layer made before the map (topoAhead.ts). */
  ahead?: Promise<TopoAhead | undefined>;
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
let abandon = () => {};

/** A tile worker for a pack of its own. */
export const tileWorker = () => new Worker(workerUrl, { type: 'module' });

export function watchWorker(w: Worker, fail: () => void, signal: AbortSignal) {
  w.addEventListener('error', fail, {signal});
  w.addEventListener('messageerror', fail, {signal});
}

/** A failed early pointer, header or compile must not poison the next attempt. */
export function resetTopoBoot() {
  stopTopoWorkers();
  delete (globalThis as {__topo?: unknown}).__topo;
}

/**
 * Stop the tile workers: the layer failed, or the page left vector Topo before making it (each
 * idle worker holds an instance of the renderer). A layer made later starts afresh.
 */
export function stopTopoWorkers() {
  if (!boot) return;
  void takeAhead(boot).then((a) => a?.layer.free());
  for (const w of boot.crew.workers) w.terminate();
  boot = undefined;
  abandon();
}

/** The layer made ahead, if there is one, becomes the caller's. */
export async function takeAhead(from: TopoBoot): Promise<TopoAhead | undefined> {
  const { ahead } = from;
  from.ahead = undefined;
  return ahead;
}

/** The map's canvas exists: a layer made ahead begins on its programs, which link while the style loads. */
export function offerCanvas(canvas: HTMLCanvasElement) {
  void boot?.ahead?.then((a) => a?.layer.attach!(canvas)).catch(() => {});
}

/** What index.html started, until it is taken. */
const early = () => (globalThis as { __topo?: { crew?: Crew } }).__topo;

/** Start (once) everything the layer waits for. `overviewFirst`: the view opens on Topo250. */
export function bootTopo(overviewFirst = false): TopoBoot {
  if (boot) return boot;
  const crew = early()?.crew ?? startCrew(workerUrl, wasmUrl);
  delete early()?.crew;
  const module = deferred<WebAssembly.Module>(), ordered = deferred<boolean>();
  const heads = [deferred<Uint8Array<ArrayBuffer>>(), deferred<Uint8Array<ArrayBuffer>>()];
  crew.lead.onmessage = ({ data }: MessageEvent<LeadReport>) => {
    if ('module' in data) module.resolve(data.module);
    else if ('ordered' in data) ordered.resolve(data.ordered);
    else if ('head' in data) heads[data.slot].resolve(data.head);
    else (data.slot == null ? module : heads[data.slot]).reject(new Error(data.error));
  };
  abandon = () => {
    crew.lead.close();
    for (const p of [module, ...heads]) p.reject(new Error('The Topo workers stopped'));
    ordered.resolve(false);
  };
  if (crew.failed) abandon();
  crew.workers[0].addEventListener('error', abandon);

  const open = async (slot: 0 | 1, pointer: TopoPointer): Promise<PackStart> => {
    if (!crew.told[slot]) crew.lead.postMessage({ slot, pointer });
    crew.told[slot] = true;
    return { pointer, head: await heads[slot].promise };
  };
  const main = pointerOf('current').then((pointer) => {
    if (!pointer) throw new Error('vector Topo pointer: HTTP 404');
    return open(0, pointer);
  });
  const overviewPointer = pointerOf('topo250');
  let overviewStart: Promise<PackStart | null> | undefined;
  const late = deferred<void>();
  const overview = () => {
    if (!overviewStart) setTimeout(late.resolve, OVERVIEW_PATIENCE_MS);
    return (overviewStart ??= overviewPointer.then((pointer) => pointer && open(1, pointer)));
  };
  for (const p of [main, overviewPointer]) p.catch(() => {});
  if (overviewFirst) overview().catch(() => {});
  return (boot = { module: module.promise, main, crew, overview, overviewLate: late.promise, ordered: ordered.promise });
}
