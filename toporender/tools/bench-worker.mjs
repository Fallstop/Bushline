// Time the app's production worker entry point on the same blocks as tile_bench.
// Pass the CSV from that example on stdin. No HTTP, browser or GPU required.
import { closeSync, fstatSync, openSync, readFileSync, readSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const [pkg, pack, count] = process.argv.slice(2);
const runs = Number(count);
if (!Number.isSafeInteger(runs) || runs < 1) throw Error('usage: bench-worker.mjs PKG PACK RUNS < tiles.csv');
const worker = await import(pathToFileURL(resolve(pkg, 'topo_web.js')));
const wasm = worker.initSync({ module: readFileSync(resolve(pkg, 'topo_web_bg.wasm')) });
const file = openSync(pack, 'r');
const fileSize = fstatSync(file).size;
function read(at, length) {
  if (!Number.isSafeInteger(at + length) || at < 0 || length < 0 || at + length > fileSize) throw Error('invalid range');
  const bytes = Buffer.alloc(length);
  if (readSync(file, bytes, 0, length, at) !== length) throw Error('truncated pack');
  return bytes;
}
worker.worker_init(read(0, read(8, 4).readUInt32LE()));
console.log('key,worker_ms,transfer_bytes,wasm_memory_bytes');
for (const row of readFileSync(0, 'utf8').trim().split('\n').slice(1)) {
  const [key, offset, length] = row.split(',');
  const [level, x, y] = key.split('/').map(Number);
  if (!/^\d+\/-?\d+\/-?\d+$/.test(key)) throw Error('invalid key');
  const block = read(Number(offset), Number(length));
  const times = [];
  let size;
  for (let i = 0; i <= runs; i++) {
    const start = performance.now();
    const out = worker.worker_prepare(level, x, y, block);
    if (i) times.push(performance.now() - start);
    size = out.byteLength;
    if (out.buffer === wasm.memory.buffer || size !== out.buffer.byteLength) throw Error('expected standalone transferable');
    const received = structuredClone(out, { transfer: [out.buffer] });
    if (i === runs && process.env.TOPO_WIRE) {
      writeFileSync(resolve(process.env.TOPO_WIRE, key.replaceAll('/', '-') + '.bin'), received);
    }
  }
  times.sort((a, b) => a - b);
  console.log([key, times[Math.floor(runs / 2)].toFixed(3), size, wasm.memory.buffer.byteLength].join(','));
}
closeSync(file);
