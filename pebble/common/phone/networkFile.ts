import { Reader } from './bytes.ts';
import type { EN } from './geo.ts';

// The walking network's file, `.tnk` version 1: toporender/crates/topo-net/src/{file,wire,tile}.rs.
// Positions are on a lattice of `quantum` metres. Tiles are cut from it on a square grid.

/** Bit of an edge's `to` that says the rest is a junction in another tile. */
const FOREIGN = 0x40000000;
/** A junction's id is its tile's index times this, plus its number in the tile. */
const PER_TILE = 65536;

export interface Attributes { kind: number; flags: number; name: string }

export interface Tile {
  index: number;
  /** For each edge: the junction it leaves, the one it reaches, what it is, and its metres. */
  from: Uint16Array;
  to: Int32Array;
  attributes: Uint16Array;
  metres: Float64Array;
  /** Edge `e` runs through points `start[e]` to `start[e + 1] - 1`, and lies in `box[4 * e]`: west, south, east, north. */
  start: Uint32Array;
  x: Int32Array;
  y: Int32Array;
  box: Int32Array;
  /** Junction `j` has the ends `endsAt[j]` to `endsAt[j + 1] - 1`: an edge times two, plus one where it arrives. */
  endsAt: Uint32Array;
  ends: Uint32Array;
  foreign: Float64Array;
  kinds: Attributes[];
}

export const tileOf = (id: number) => Math.floor(id / PER_TILE);
export const junctionOf = (id: number) => id % PER_TILE;
export const startId = (tile: Tile, edge: number) => tile.index * PER_TILE + tile.from[edge];
export function endId(tile: Tile, edge: number): number {
  const to = tile.to[edge];
  return to & FOREIGN ? tile.foreign[to ^ FOREIGN] : tile.index * PER_TILE + to;
}

/** Gathers the even bits of a Morton code. */
function squeeze(v: number): number {
  v &= 0x55555555;
  v = (v | v >>> 1) & 0x33333333;
  v = (v | v >>> 2) & 0x0f0f0f0f;
  v = (v | v >>> 4) & 0x00ff00ff;
  return (v | v >>> 8) & 0xffff;
}

export const headLength = (start: Uint8Array): number => {
  const read = new Reader(start);
  if (read.text(8) !== 'TOPONETW') throw new Error('Not a walking network');
  return read.u32();
};

export class NetworkFile {
  readonly quantum: number;
  private readonly size: number;
  private readonly tiles: { x: number; y: number; first: number; length: number }[] = [];
  private readonly numbers = new Map<string, number>();

  constructor(head: Uint8Array) {
    const read = new Reader(head);
    read.take(12);
    if (read.varint() !== 1) throw new Error('This walking network needs a newer Bushline');
    this.quantum = read.f64();
    this.size = read.varint();
    read.text(read.varint());
    for (let sources = read.varint(); sources--;) read.text(read.varint());
    let x = 0, y = 0, first = headLength(head);
    for (let left = read.varint(); left--;) {
      x += read.zigzag();
      y += read.zigzag();
      const length = read.varint();
      this.numbers.set(x + ',' + y, this.tiles.length);
      this.tiles.push({ x, y, first, length });
      first += length;
    }
  }

  /** The tiles within `reach` of a point, in lattice steps. */
  around([x, y]: EN, reach: number): number[] {
    const out: number[] = [], cell = (v: number) => Math.floor(v / this.size);
    for (let row = cell(Math.floor(y - reach)); row <= cell(Math.ceil(y + reach)); row++)
      for (let column = cell(Math.floor(x - reach)); column <= cell(Math.ceil(x + reach)); column++) {
        const tile = this.numbers.get(column + ',' + row);
        if (tile !== undefined) out.push(tile);
      }
    return out;
  }

  /** The first and last byte of a tile, a zstd frame. */
  range(tile: number): [number, number] {
    const { first, length } = this.tiles[tile];
    return [first, first + length - 1];
  }

  /** A tile from its bytes after zstd. */
  decode(index: number, raw: Uint8Array): Tile {
    const at = this.tiles[index], west = at.x * this.size, south = at.y * this.size;
    const read = new Reader(raw);

    const junctions = read.varint(), jx = new Int32Array(junctions), jy = new Int32Array(junctions);
    for (let i = 0, code = 0; i < junctions; i++) {
      code += read.varint();
      jx[i] = west + squeeze(code);
      jy[i] = south + squeeze(code >>> 1);
    }

    const foreigners = read.varint(), foreign = new Float64Array(foreigners);
    const fx = new Int32Array(foreigners), fy = new Int32Array(foreigners);
    for (let i = 0; i < foreigners; i++) {
      const x = at.x + read.zigzag(), y = at.y + read.zigzag();
      foreign[i] = this.numbers.get(x + ',' + y)! * PER_TILE + read.varint();
      fx[i] = west + read.zigzag();
      fy[i] = south + read.zigzag();
    }

    const coded: [number, number, number][] = [], names = [''];
    for (let left = read.varint(); left--;) coded.push([read.varint(), read.varint(), read.varint()]);
    for (let left = read.varint(); left--;) names.push(read.text(read.varint()));
    const kinds = coded.map(([kind, flags, name]) => ({ kind, flags, name: names[name] }));

    const edges = read.varint();
    const from = new Uint16Array(edges), to = new Int32Array(edges), attributes = new Uint16Array(edges);
    for (let e = 0, a = 0; e < edges; e++) {
      from[e] = a += read.varint();
      const b = read.varint();
      to[e] = b & 1 ? FOREIGN | b >> 1 : a + (b >> 2 ^ -(b >> 1 & 1));
      attributes[e] = read.varint();
    }

    const start = new Uint32Array(edges + 1);
    for (let e = 0; e < edges; e++) start[e + 1] = start[e] + read.varint() + 2;
    const x = new Int32Array(start[edges]), y = new Int32Array(start[edges]);
    const metres = new Float64Array(edges), box = new Int32Array(4 * edges);
    for (let e = 0; e < edges; e++) {
      const last = start[e + 1] - 1, b = to[e];
      let px = jx[from[e]], py = jy[from[e]], x0 = px, x1 = px, y0 = py, y1 = py, length = 0;
      x[start[e]] = px;
      y[start[e]] = py;
      for (let i = start[e] + 1; i <= last; i++) {
        let nx, ny;
        if (i < last) { nx = px + read.zigzag(); ny = py + read.zigzag(); }
        else if (b & FOREIGN) { nx = fx[b ^ FOREIGN]; ny = fy[b ^ FOREIGN]; }
        else { nx = jx[b]; ny = jy[b]; }
        length += Math.sqrt((nx - px) * (nx - px) + (ny - py) * (ny - py));
        x[i] = px = nx;
        y[i] = py = ny;
        x0 = Math.min(x0, px); x1 = Math.max(x1, px);
        y0 = Math.min(y0, py); y1 = Math.max(y1, py);
      }
      metres[e] = length * this.quantum;
      box.set([x0, y0, x1, y1], 4 * e);
    }
    if (read.left) throw new Error('A walking network tile is damaged');

    const endsAt = new Uint32Array(junctions + 1);
    const arrives = (e: number) => !(to[e] & FOREIGN) && to[e] !== from[e];
    for (let e = 0; e < edges; e++) {
      endsAt[from[e] + 1]++;
      if (arrives(e)) endsAt[to[e] + 1]++;
    }
    for (let j = 0; j < junctions; j++) endsAt[j + 1] += endsAt[j];
    const next = endsAt.slice(), ends = new Uint32Array(endsAt[junctions]);
    for (let e = 0; e < edges; e++) {
      ends[next[from[e]]++] = e * 2;
      if (arrives(e)) ends[next[to[e]]++] = e * 2 + 1;
    }
    return { index, from, to, attributes, metres, start, x, y, box, endsAt, ends, foreign, kinds };
  }
}
