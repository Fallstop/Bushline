import { SORRY, TELL, ASK } from './messages.ts';
import { Reader, Writer } from './bytes.ts';
import { after } from './http.ts';
import type { GridPack } from './pack.ts';
import type { Radio } from './radio.ts';

const PER_BLOCK = 4;
const HEAD = 7;  // of a tile in a message
const LOADING = 8;  // tiles at a time, which are two or three blocks
const SLOW_MS = 700;  // for a tile, and those that are here go without it

/** The 16 tiles of a map block. */
export function splitBlock(block: Uint8Array): Uint8Array[] {
  const lengths = new Reader(block), tiles: Uint8Array[] = [];
  let at = 2 * PER_BLOCK * PER_BLOCK;
  for (let i = 0; i < PER_BLOCK * PER_BLOCK; i++) {
    const length = lengths.u16();
    tiles.push(block.subarray(at, at + length));
    at += length;
  }
  return tiles;
}

export interface TileKey { level: number; x: number; y: number }

/** A tile's bytes, empty where the map has none: open sea. */
export async function tile(map: GridPack<Uint8Array[]>, { level, x, y }: TileKey): Promise<Uint8Array> {
  const block = await map.block(4 << level, x >> 2, y >> 2);
  return block ? block[(y & 3) * PER_BLOCK + (x & 3)] : new Uint8Array(0);
}

export function readKeys(body: Reader): TileKey[] {
  const keys: TileKey[] = [];
  while (body.left >= 5) keys.push({ level: body.u8(), x: body.u16(), y: body.u16() });
  return keys;
}

/** The last request of each type, which takes the place of those before it. */
const latest: { [type: number]: TileKey[] } = {};

/** A tile on its way. `soon` is over once it is here, or late. */
interface Coming { key: TileKey; bytes?: Uint8Array | null; here: Promise<unknown>; soon: Promise<unknown> }

/**
 * Sends tiles in as few messages as they fit in, for each holds the fast link for ten seconds,
 * and the first ones asked for first, but for any that hang. Stops when more are asked for.
 */
export async function sendTiles(radio: Radio, map: Promise<GridPack<Uint8Array[]>>, keys: TileKey[], type: typeof TELL.tiles | typeof TELL.keep = TELL.tiles): Promise<void> {
  latest[type] = keys;
  const coming: Coming[] = [];
  let page = new Writer(), asked = 0, failed = false;
  const pass = async () => {
    const full = page;
    page = new Writer();
    return !full.length || await radio.send(type, full.done());
  };
  // Not all at once, so that a request that is dropped leaves little behind in the way of the next.
  const more = (room: number) => { while (asked < keys.length && coming.length < room) coming.push(load(keys[asked++])); };
  for (more(LOADING); coming.length; more(LOADING)) {
    await coming[0].soon;
    const next = coming.filter((tile) => tile.bytes !== undefined)[0];
    if (latest[type] !== keys) return;
    if (!next) {
      if (!await pass() || latest[type] !== keys) return;
      more(coming.length + LOADING);
      const any = coming.map((tile) => tile.here);
      if (asked < keys.length) any.push(after(SLOW_MS, null));
      await Promise.race(any);
      continue;
    }
    coming.splice(coming.indexOf(next), 1);
    const { key, bytes } = next;
    if (!bytes) {
      failed = true;
      continue;
    }
    if (page.length + HEAD + bytes.length > radio.most && (!await pass() || latest[type] !== keys)) return;
    page.u8(key.level).u16(key.x).u16(key.y).u16(bytes.length).put(bytes);
  }
  if (await pass() && failed && latest[type] === keys) await radio.send(TELL.sorry, new Writer().u8(type === TELL.keep ? ASK.keep : ASK.tiles).u8(SORRY.noNetwork).done());

  function load(key: TileKey): Coming {
    const one = { key } as Coming;
    one.here = map.then((from) => tile(from, key)).then((bytes) => { one.bytes = bytes; }, () => { one.bytes = null; });
    one.soon = Promise.race([one.here, after(SLOW_MS, null)]);
    return one;
  }
}
