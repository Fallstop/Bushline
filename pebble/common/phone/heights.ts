// Height above sea level anywhere in the country, from the national grid (pebble/docs/formats.md, "Heights block").
import { distance, type EN } from './geo.ts';
import { GridPack, type PackFile, type Read } from './pack.ts';

export const SPACING = 62.5;
const NORTH = 8192000, SIDE = 8000, STEP = 2;
const ROW = SIDE / SPACING + 1;
const ESCAPE = 24, RAW_BITS = 16;
const KEEP = 8, AT_ONCE = 4;

export class Heights {
  private readonly pack: GridPack<Uint16Array>;

  constructor(read: Read, file: PackFile) {
    this.pack = new GridPack(read, file, decode, KEEP);
  }

  /** Metres, or undefined where there is no data, as in the open sea. */
  heightAt(E: number, N: number): Promise<number | undefined> {
    return heightIn((x, y) => this.pack.block(SPACING, x, y), E, N);
  }

  /**
   * The posts themselves, row by row, in metres, 0 where there are none. `x`, `y` is the north west one,
   * counted from the grid's corner: E = 62.5 x, N = 8192000 - 62.5 y.
   */
  async posts(x: number, y: number, cols: number, rows: number): Promise<Float32Array> {
    const all = new Float32Array(cols * rows), reads: Promise<void>[] = [], side = ROW - 1;
    for (let by = Math.floor(y / side); by * side < y + rows; by++) {
      for (let bx = Math.floor(x / side); bx * side < x + cols; bx++) {
        reads.push(Promise.resolve(reads[reads.length - AT_ONCE]).then(async () => {
          const posts = await this.pack.block(SPACING, bx, by);
          if (!posts) return;
          const left = Math.max(x, bx * side), right = Math.min(x + cols, (bx + 1) * side);
          const top = Math.max(y, by * side), bottom = Math.min(y + rows, (by + 1) * side);
          for (let j = top; j < bottom; j++) {
            for (let i = left; i < right; i++) all[(j - y) * cols + i - x] = Math.max(posts[(j - by * side) * ROW + i - bx * side] - 1, 0) * STEP;
          }
        }));
      }
    }
    await Promise.all(reads);
    return all;
  }

  /** `count` heights evenly spaced along a line, the first and last at its ends. A line of no points has none. */
  profile(line: readonly EN[], count: number): Promise<(number | undefined)[]> {
    // A long line crosses more blocks than the pack keeps.
    const blocks = new Map<string, Promise<Uint16Array | undefined>>();
    const reads: Promise<unknown>[] = [];
    const block = (x: number, y: number) => {
      const key = `${x}/${y}`;
      let read = blocks.get(key);
      if (!read) {
        // Dozens at once would share a weak signal until every one of them timed out.
        read = Promise.resolve(reads[reads.length - AT_ONCE]).then(() => this.pack.block(SPACING, x, y));
        reads.push(read);
        blocks.set(key, read);
      }
      return read;
    };
    return Promise.all(spread(line, count).map(([E, N]) => heightIn(block, E, N)));
  }
}

async function heightIn(block: (x: number, y: number) => Promise<Uint16Array | undefined>, E: number, N: number) {
  const x = Math.floor(E / SIDE), y = Math.floor((NORTH - N) / SIDE);
  const posts = await block(x, y);
  if (!posts) return;
  const u = (E - x * SIDE) / SPACING, v = (NORTH - y * SIDE - N) / SPACING;
  const i = Math.floor(u), j = Math.floor(v), at = j * ROW + i;
  const a = posts[at], b = posts[at + 1], c = posts[at + ROW], d = posts[at + ROW + 1];
  if (!(a && b && c && d)) return;
  const upper = a + (b - a) * (u - i), lower = c + (d - c) * (u - i);
  return (upper + (lower - upper) * (v - j) - 1) * STEP;
}

function spread(line: readonly EN[], count: number): EN[] {
  if (!line.length) return [];
  const along = [0];
  for (let i = 1; i < line.length; i++) along.push(along[i - 1] + distance(line[i - 1], line[i]));
  const last = line.length - 1, result: EN[] = [];
  for (let n = 0, i = 0; n < count; n++) {
    const metres = count > 1 ? along[last] * n / (count - 1) : 0;
    while (i < last - 1 && along[i + 1] < metres) i++;
    const from = line[i], to = line[Math.min(i + 1, last)];
    const part = i < last ? Math.min((metres - along[i]) / (along[i + 1] - along[i] || 1), 1) : 0;
    result.push([from[0] + (to[0] - from[0]) * part, from[1] + (to[1] - from[1]) * part]);
  }
  return result;
}

/** Posts row by row: 0 for no data, else 1 + metres / STEP. */
function decode(bytes: Uint8Array): Uint16Array {
  const posts = new Uint16Array(ROW * ROW);
  // The next bits, from the top, and how many of them are real.
  let bits = 0, held = 0, next = 0;
  const fill = () => {
    for (; held <= 24; held += 8) bits |= bytes[next++] << (24 - held);
  };
  const skip = (n: number) => {
    bits <<= n;
    held -= n;
  };
  for (let j = 0, at = 0; j < ROW; j++) {
    fill();
    const k = bits >>> 28;
    skip(4);
    for (let i = 0; i < ROW; i++, at++) {
      fill();
      const ones = Math.clz32(~bits), raw = ones >= ESCAPE, low = raw ? RAW_BITS : k;
      skip(raw ? ESCAPE : ones + 1);
      fill();
      // Two shifts, because one of 32 places would do nothing.
      const rest = (raw ? 0 : ones << k) | bits >>> 1 >>> (31 - low);
      skip(low);

      const a = i ? posts[at - 1] : 0, b = j ? posts[at - ROW] : 0;
      let guess = a + b;
      if (i && j) {
        const c = posts[at - ROW - 1], least = a < b ? a : b, most = a < b ? b : a;
        guess = c >= most ? least : c <= least ? most : guess - c;
      }
      posts[at] = guess + (rest >>> 1 ^ -(rest & 1));
    }
  }
  if (next - (held >> 3) !== bytes.length) throw Error('A block of heights is damaged');
  return posts;
}
