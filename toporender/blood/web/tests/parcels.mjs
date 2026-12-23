// Compare the module's parcels with those of the native build, byte for byte by their SHA-256.
//   check PACK COUNT | node web/tests/parcels.mjs PKG PACK
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { openPack } from './packs.mjs';

const [pkg, path] = process.argv.slice(2);
const topo = await import(resolve(pkg, 'topo_web.js'));
topo.initSync({ module: readFileSync(join(pkg, 'topo_web_bg.wasm')) });
const pack = openPack(path);
topo.worker_init(pack.head);

let tiles = 0, bytes = 0;
const levels = {}, differ = [];
for (const row of readFileSync(0, 'utf8').trim().split('\n').slice(1)) {
  const [key, offset, length, size, sha256] = row.split(',');
  const [level, x, y] = key.split('/').map(Number);
  const block = pack.read(Number(offset), Number(length));
  assert.ok(topo.worker_check(block), key);
  const parcel = topo.worker_prepare(level, x, y, block);
  assert.equal(parcel.byteOffset, 0);
  if (parcel.length !== Number(size) || createHash('sha256').update(parcel).digest('hex') !== sha256) differ.push(key);
  tiles++;
  bytes += parcel.length;
  levels[level] = (levels[level] ?? 0) + 1;
}
console.log({ tiles, bytes, levels, differ: differ.length });
assert.deepEqual(differ, []);
