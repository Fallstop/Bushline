// Grid packs, read by range (pebble/docs/formats.md).
import { fromUtf8 } from './bytes.ts';

/** Exactly bytes `first` to `last` of a file, both included, or a failure. */
export type Read = (url: string, first: number, last: number) => Promise<Uint8Array>;

/** What watch.json says of a pack. */
export interface PackFile {
  url: string;
  headBytes: number;
}

interface Layer {
  unit: number;
  x0: number;
  y0: number;
  cols: number;
  rows: number;
  table: number;
}

interface Head {
  view: DataView;
  layers: Layer[];
}

const MAGIC = 'BUSHGRID', VERSION = 1, JSON_AT = 20;
const PAGE = 32, LENGTHS = 2 * PAGE * PAGE;

export class GridPack<T> {
  private readonly read: Read;
  private readonly file: PackFile;
  private readonly decode: (block: Uint8Array) => T;
  private readonly keep: number;
  private readonly heads = new Map<string, Promise<Head>>();
  private readonly pages = new Map<number, Promise<Uint32Array>>();
  private readonly coming = new Map<string, Promise<T | undefined>>();
  /** Least recently used first. */
  private readonly kept = new Map<string, T>();

  /** `decode` turns a block's bytes into what the last `keep` blocks used are held as. */
  constructor(read: Read, file: PackFile, decode: (block: Uint8Array) => T, keep: number) {
    this.read = read;
    this.file = file;
    this.decode = decode;
    this.keep = keep;
  }

  /** The block at a column and row of the lattice, or undefined if it has nothing in it. A failed read is not remembered. */
  async block(unit: number, x: number, y: number): Promise<T | undefined> {
    const key = `${unit}/${x}/${y}`;
    const held = this.kept.get(key);
    if (held === undefined) return once(this.coming, key, () => this.fetch(key, unit, x, y));
    this.remember(key, held);
    return held;
  }

  private async fetch(key: string, unit: number, x: number, y: number) {
    const page = await this.page(unit, Math.floor(x / PAGE), Math.floor(y / PAGE));
    const slot = modulo(y) * PAGE + modulo(x);
    let block: T | undefined;
    if (page && page[slot + 1] > page[slot]) {
      block = this.decode(await this.range(page[slot], page[slot + 1] - page[slot]));
      this.remember(key, block);
    }
    this.coming.delete(key);
    return block;
  }

  private remember(key: string, block: T) {
    this.kept.delete(key);
    this.kept.set(key, block);
    if (this.kept.size > this.keep) this.kept.delete(this.kept.keys().next().value!);
  }

  /** Where each block of a page starts in the file, and where the last one ends. */
  private async page(unit: number, x: number, y: number) {
    const { view, layers } = await once(this.heads, this.file.url, () => this.head());
    const layer = layers.find(l => l.unit === unit);
    if (!layer) return;
    const column = x - layer.x0, row = y - layer.y0;
    // Worded so that NaN, from a position off the projection, is outside too.
    if (!(column >= 0 && row >= 0 && column < layer.cols && row < layer.rows)) return;
    const at = view.getUint32(layer.table + 4 * (row * layer.cols + column), true);
    if (!at) return;
    return once(this.pages, at, async () => {
      const lengths = viewOf(await this.range(at, LENGTHS));
      const starts = new Uint32Array(PAGE * PAGE + 1);
      starts[0] = at + LENGTHS;
      for (let i = 0; i < PAGE * PAGE; i++) starts[i + 1] = starts[i] + lengths.getUint16(2 * i, true);
      return starts;
    });
  }

  private async head(): Promise<Head> {
    const bytes = await this.range(0, this.file.headBytes);
    const view = viewOf(bytes);
    if (String.fromCharCode(...bytes.subarray(0, 8)) !== MAGIC || view.getUint32(8, true) !== VERSION) {
      throw Error(`${this.file.url} is not a grid pack this can read`);
    }
    const end = JSON_AT + view.getUint32(16, true);
    return { view, layers: JSON.parse(fromUtf8(bytes.subarray(JSON_AT, end))).layers };
  }

  private range(first: number, length: number) {
    return this.read(this.file.url, first, first + length - 1);
  }
}

/** Joins calls for the same key, and forgets one that failed so that the next tries again. */
function once<K, V>(made: Map<K, Promise<V>>, key: K, make: () => Promise<V>): Promise<V> {
  let result = made.get(key);
  if (!result) {
    result = make();
    made.set(key, result);
    result.catch(() => made.delete(key));
  }
  return result;
}

function modulo(n: number) {
  return ((n % PAGE) + PAGE) % PAGE;
}

function viewOf(bytes: Uint8Array) {
  return new DataView(bytes.buffer, bytes.byteOffset, bytes.length);
}
