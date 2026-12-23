// Packs for the scripts and tests: a file on disk, and one made up here.
import { closeSync, openSync, readSync } from 'node:fs';
import { zstdCompressSync } from 'node:zlib';

export function openPack(path) {
  const file = openSync(path, 'r');
  const read = (at, length) => {
    const bytes = new Uint8Array(length);
    if (readSync(file, bytes, 0, length, at) !== length) throw Error('truncated pack');
    return bytes;
  };
  const head = read(0, new DataView(read(0, 12).buffer).getUint32(8, true));
  return { head, read, close: () => closeSync(file) };
}

const uint = (v) => {
  const out = [];
  for (; v > 127; v = Math.floor(v / 128)) out.push(v % 128 + 128);
  return [...out, v];
};
const int = (v) => uint(v < 0 ? -2 * v - 1 : 2 * v);
const f64 = (v) => [...new Uint8Array(new Float64Array([v]).buffer)];
const f32 = (v) => [...new Uint8Array(new Float32Array([v]).buffer)];
const text = (s) => [...new TextEncoder().encode(s)];
const squeeze = (bytes) => new Uint8Array(zstdCompressSync(Uint8Array.from(bytes)));

/** 50 m to a millimetre and one plate, which prints black. No fonts, symbols or patterns. */
const style = [...text('TPS1'), ...f64(50), 0, 0, 0, 1, 5, ...text('black'), ...Array(768).fill(0), 1, 0, 0, 0, 0, 255];
const tile = (...marks) => squeeze([...text('TPT1'), ...f64(0), ...f64(0), 0, marks.length, ...marks.flat()]);

/** A black square with a corner on the tile's own. */
export const square = (side) => tile([
  ...int(0), 0, 0, 0, 0, 255, 1, 1, 4, ...int(0), ...int(0), ...int(side), ...int(0), ...int(0), ...int(side), ...int(-side), ...int(0),
]);
/** The same square under a pattern that the style lacks. */
export const stray = tile([
  ...int(0), 1 << 1, 9, 1, 1, 4, ...int(0), ...int(0), ...int(100), ...int(0), ...int(0), ...int(100), ...int(-100), ...int(0),
]);

/** A header over 1 km tiles from NZTM 1,600,000, 5,400,000 whose blocks take `sizes` bytes. */
export function madeHead(tiles) {
  const packed = squeeze(style);
  let head = [];
  for (let length = -1; length !== head.length;) {
    length = head.length;
    let at = length;
    const rows = tiles.flatMap(([level, x, y, size]) => {
      const row = [level, ...int(x), ...int(y), ...uint(at), ...uint(size)];
      at += size;
      return row;
    });
    head = [
      ...text('TOPOPACK'), ...new Uint8Array(new Uint32Array([length]).buffer), 4, ...f64(1_600_000), ...f64(5_400_000), ...f64(1000),
      ...uint(packed.length), ...packed, ...uint(tiles.length), ...rows,
    ];
  }
  return Uint8Array.from(head);
}
