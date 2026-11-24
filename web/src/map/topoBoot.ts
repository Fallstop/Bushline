// What vector Topo needs before its layer can be made: the packs' pointers and headers, and the
// compiled renderer. `bootTopo` starts them together and is called as early as the page knows it
// will draw vector Topo (before the map exists); the layer awaits the same promises.

import wasmUrl from '../topo/pkg/topo_web_bg.wasm?url';
import { packRange } from './packCache';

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
   * Topo250, or null without one (it is optional: the main pack's own overview levels then serve).
   * Its header downloads on the first call: at once for a view that opens on it, else once the
   * main pack's first view is in, so that it does not share a slow link with what is on screen.
   */
  overview: () => Promise<PackStart | null>;
}

/** Bytes asked for in a pack's first request when its pointer does not say how long its header is: more than a national pack's. */
const HEAD_GUESS = 256 << 10;

/** The pack's header, read with one range request, or two if the pointer gave no length and the guess was short. */
async function packHead(pointer: TopoPointer): Promise<Uint8Array> {
  const first = (await packRange(pointer.url, 0, pointer.headBytes ?? HEAD_GUESS)).bytes;
  if (first.length < 12 || new TextDecoder().decode(first.subarray(0, 8)) !== 'TOPOPACK') throw new Error('not a topo pack');
  const headLen = new DataView(first.buffer, first.byteOffset).getUint32(8, true);
  return headLen <= first.length ? first.slice(0, headLen) : (await packRange(pointer.url, 0, headLen)).bytes;
}

/** A pointer: from the request index.html made while the app's code was still downloading, else fetched now. */
async function pointerOf(name: 'current' | 'topo250'): Promise<TopoPointer | null> {
  const early = await (globalThis as { __topo?: { [name: string]: Promise<TopoPointer | null> | undefined } }).__topo?.[name];
  if (early) return early;
  const res = await fetch(`/topo/${name}.json`, { cache: 'no-cache' });
  if (res.ok) return res.json();
  if (res.status === 404) return null;
  throw new Error(`vector Topo pointer: HTTP ${res.status}`);
}

let boot: TopoBoot | undefined;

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
  const overview = () =>
    (overviewStart ??= overviewPointer
      .then(async (pointer) => (pointer ? { pointer, head: await packHead(pointer) } : null))
      .catch((e) => {
        console.warn('vector Topo250 unavailable:', e);
        return null;
      }));
  for (const p of [module, main, overviewPointer]) p.catch(() => {});
  if (overviewFirst) void overview();
  return (boot = { module, main, overview });
}
