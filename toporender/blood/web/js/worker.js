// What tile workers call, and what the page asks of a pack's header for offline maps.

import { call, drop, instance } from './load.js';
import { ask, giveBack, reply } from './reply.js';

const inWorker = typeof WorkerGlobalScope !== 'undefined';

// The page sends a tile's buffer back once the GPU has the tile. That is between this file and `layer.js`, and
// listening here comes before the worker's own handler, which need not know.
if (inWorker) {
  addEventListener('message', (event) => {
    if (!(event.data?.spare instanceof ArrayBuffer)) return;
    event.stopImmediatePropagation();
    giveBack(event.data.spare);
  });
}

/** The headers given to `worker_init`, by slot, to start again from after a trap or a rest. */
const heads = [];
/** The handle of this worker's shop, and the instance it lives in. */
let shop, home;

/** Pages of memory a shop starts with. Growing by a few at a time took a fifth of its first tile. */
const PAGES = 256;
/** A shop that rests this long goes, and with it memory for the largest tile it saw. */
const REST_MS = 10_000;
let rest;

function openShop() {
  if (home === instance()) return shop;
  // Without so much to be had it grows as it goes.
  try { instance().memory.grow(PAGES); } catch { /* */ }
  shop = call('web_shop_new');
  home = instance();
  heads.forEach((head, slot) => ask('web_shop_open', shop, slot, head));
  return shop;
}

/** The shop, for a tile. */
function shopAtWork() {
  if (inWorker) {
    clearTimeout(rest);
    rest = setTimeout(startOver, REST_MS);
  }
  return openShop();
}

/** Open an empty shop in place of this one, at once: only when more memory is asked for do browsers free the old one's. */
function startOver() {
  drop();
  try { openShop(); } catch { /* The next tile says what is wrong. */ }
}

/** Take the header of the pack in `slot`, 0 or 1. One that cannot be read throws, and the pack before it stays. */
export function worker_init(bytes, slot = 0) {
  ask('web_shop_open', openShop(), slot, bytes);
  heads[slot] = new Uint8Array(bytes);
}

/** Whether a tile's stored block, of the pack in slot 0, is sound. */
export function worker_check(block) { return ask('web_shop_check', shopAtWork(), block) === 1; }

/** Decode and mesh one tile's stored block: a buffer to transfer to the page. */
export function worker_prepare(level, tx, ty, block, slot = 0) {
  ask('web_shop_prepare', shopAtWork(), slot, level, tx, ty, block);
  return reply();
}

function doubles() {
  const bytes = reply();
  return new Float64Array(bytes.buffer.slice(0, bytes.length));
}

/** Offsets and lengths, in turn, of the tiles that share ground with a box of longitudes and latitudes. */
export function tiles_in(header, west, south, east, north) {
  ask('web_tiles_in', header, west, south, east, north);
  return doubles();
}

/** The same for the tiles an outline touches. */
export function tiles_under(header, outline) {
  ask('web_tiles_under', header, outline);
  return doubles();
}

/** An outline round a route, whose runs a pair of NaNs parts. Empty where a rectangle serves. */
export function trip_outline(xy) {
  call('web_trip_outline', xy);
  return doubles();
}

/** Whether a pack's header can still be read. */
export function valid_index(header) { return call('web_index_valid', header) !== 0; }
