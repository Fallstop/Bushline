// node --test web/tests/worker.test.mjs     (tests out/pkg, or the folder in TOPO_PKG)
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import { setFlagsFromString } from 'node:v8';
import { runInNewContext } from 'node:vm';
import { madeHead, square, stray } from './packs.mjs';

const pkg = process.env.TOPO_PKG ?? fileURLToPath(new URL('../../out/pkg', import.meta.url));
const topo = await import(join(pkg, 'topo_web.js'));
const { instance, imports, call, drop } = await import(join(pkg, 'load.js'));
const { giveBack, reply } = await import(join(pkg, 'reply.js'));
const wasm = readFileSync(join(pkg, 'topo_web_bg.wasm'));
const head = madeHead([[0, 0, 0, 40], [0, 5, 0, 40], [1, 0, 0, 40], [5, 0, 0, 40]]);
const prepared = (side) => topo.worker_prepare(0, 0, 0, square(side));

test('nothing works before the module is loaded', () => {
  assert.throws(() => topo.valid_index(head), /not loaded/);
});

test('loads from a compiled module and once only', async () => {
  const module = new WebAssembly.Module(wasm);
  await topo.default({ module_or_path: module });
  const exports = instance();
  assert.ok(exports.memory instanceof WebAssembly.Memory);
  await topo.default();
  assert.equal(topo.initSync({ module: wasm }), exports);
});

test('an instance let go is not kept by what a worker keeps of the start', async () => {
  setFlagsFromString('--expose-gc');
  const collect = runInNewContext('gc'), old = new WeakRef(instance()), started = topo.default();
  drop();
  await new Promise(setImmediate);
  collect();
  assert.equal(old.deref(), undefined);
  assert.equal(await started, undefined);
});

test('a worker without a pack says so', () => {
  assert.throws(() => prepared(100), { message: 'worker_init has not run' });
  assert.throws(() => topo.worker_check(square(100)), { message: 'worker_init has not run' });
});

test('a header that cannot be read throws and leaves the pack before it', () => {
  topo.worker_init(head);
  const before = prepared(100);
  assert.throws(() => topo.worker_init(head.subarray(0, 100)), /Truncated/);
  assert.throws(() => topo.worker_init(new Uint8Array(0)), /NotAPack/);
  assert.deepEqual(prepared(100), before);
});

test('a worker serves a second pack beside the first, after a trap too', () => {
  assert.throws(() => topo.worker_prepare(0, 0, 0, square(100), 1), { message: 'worker_init has not run' });
  topo.worker_init(head, 1);
  const second = topo.worker_prepare(0, 0, 0, square(100), 1);
  assert.deepEqual(second, prepared(100));
  assert.throws(() => topo.worker_prepare(40, 0, 0, square(100), 1), /stopped/);
  assert.deepEqual(topo.worker_prepare(0, 0, 0, square(100), 1), second);
  assert.throws(() => topo.worker_init(head, 2), { message: 'worker_init has not run' });
});

test('a tile comes back in a buffer of its own, and the next one does not touch it', () => {
  const first = prepared(100), copy = first.slice();
  assert.equal(first.byteLength, first.buffer.byteLength);
  assert.notEqual(first.buffer, instance().memory.buffer);
  assert.notDeepEqual(prepared(200), first);
  assert.deepEqual(first, copy);
  const [front] = new Uint32Array(first.buffer, 0, 1);
  // Four corners of 8 bytes and six short indices.
  assert.equal(first.length, front + 4 * 8 + 6 * 2);
});

test('a damaged block is refused, and is no trap', () => {
  const before = instance();
  const cut = square(100).subarray(0, 20);
  assert.equal(topo.worker_check(square(100)), true);
  assert.equal(topo.worker_check(cut), false);
  assert.equal(topo.worker_check(new Uint8Array(0)), false);
  assert.equal(topo.worker_check(stray), false);
  assert.throws(() => topo.worker_prepare(0, 3, -4, cut), /^Error: tile 0\/3\/-4: /);
  assert.equal(instance(), before);
});

test('a trap is an Error, and the next tile is prepared in a fresh instance', () => {
  const before = prepared(100), trapped = instance();
  for (let i = 0; i < 3; i++) {
    // No block traps, but no pack has a level 40 either, and its tiles' sides overflow.
    assert.throws(() => topo.worker_prepare(40, 0, 0, square(100)), (err) => {
      assert.ok(err instanceof Error && err.cause instanceof WebAssembly.RuntimeError);
      assert.match(err.message, /stopped: trap \d+ in .+, expression \d+/);
      return true;
    });
    assert.deepEqual(prepared(100), before);
  }
  assert.notEqual(instance(), trapped);
  assert.equal(topo.worker_check(square(100)), true);
});

test('an unknown handle is refused', () => {
  assert.equal(call('web_shop_prepare', 0n, 0, 0, 0, 0, square(100)), 0);
});

test('many tiles leave the memory where it was', () => {
  prepared(100);
  const size = instance().memory.buffer.byteLength;
  for (let i = 0; i < 3000; i++) prepared(100 + i % 7);
  assert.equal(instance().memory.buffer.byteLength, size);
});

test('a buffer that was given back serves the next reply it is long enough for, once', () => {
  const { host_reply_open: open, host_reply_part: part } = imports.env;
  const posted = (len) => { open(len); part(0, len, 1); return reply(); };
  const first = posted(100_000), { buffer } = first;
  // Long replies have room to spare.
  assert.ok(first.length === 100_000 && buffer.byteLength > 100_000);
  giveBack(new ArrayBuffer(80_000));
  giveBack(buffer);
  const again = posted(90_000);
  assert.ok(again.length === 90_000 && again.buffer === buffer);
  assert.notEqual(posted(90_000).buffer, buffer);
  // Short ones do not, since whoever asks may take the whole buffer.
  assert.equal(posted(1000).buffer.byteLength, 1000);
});

test('of more than two buffers given back the smallest is freed at once', () => {
  const given = [70_000, 90_000, 80_000].map((length) => new ArrayBuffer(length));
  given.forEach(giveBack);
  assert.deepEqual(given.map((buffer) => buffer.byteLength), [0, 90_000, 80_000]);
});

test('a worker that let its memory go carries on', () => {
  const before = prepared(100), old = instance();
  drop();
  assert.deepEqual(prepared(100), before);
  assert.notEqual(instance(), old);
});

test('views of memory follow its growth', () => {
  const before = instance().memory.buffer.byteLength;
  // Longer than all of memory, so taking it in must grow it.
  const long = new Uint8Array(before + 1_000_000);
  long.set(head);
  assert.equal(topo.valid_index(long), true);
  assert.ok(instance().memory.buffer.byteLength > before);
  assert.equal(prepared(100).length > 0, true);
});

test('offline questions: which tiles, which outline, a sound index', () => {
  assert.equal(topo.valid_index(head), true);
  assert.equal(topo.valid_index(head.subarray(0, 60)), false);
  assert.equal(topo.valid_index(madeHead([[1, 0, 0, 40]])), false);
  const at = head.length;
  // Round the origin; levels past the widest a map draws are left out.
  assert.deepEqual([...topo.tiles_in(head, 173.0001, -41.56, 173.0005, -41.5)], [at, 40, at + 80, 40]);
  assert.equal(topo.tiles_in(head, 170, -44, 170.1, -43.9).length, 0);
  assert.throws(() => topo.tiles_under(head, new Float64Array([173, -41])), { message: 'Invalid map boundary' });
  assert.throws(() => topo.tiles_in(head.subarray(0, 60), 173, -42, 174, -41), /Truncated/);
  const route = new Float64Array([172.9, -41.65, 173.1, -41.45]);
  const outline = topo.trip_outline(route);
  assert.ok(outline instanceof Float64Array && outline.length >= 6);
  assert.deepEqual([...topo.tiles_under(head, outline)], [at, 40, at + 80, 40]);
  assert.equal(topo.trip_outline(new Float64Array(0)).length, 0);
});

test('a tile of a second pack that a layer was made without does it no harm', () => {
  const worker = {}, layer = new topo.TopoLayer(head, '/pack', [worker]);
  worker.onmessage({ data: { key: [0, 0, 0], data: prepared(100), slot: 1 } });
  worker.onmessage({ data: { key: [0, 0, 0], error: 'cut off', slot: 1 } });
  assert.equal(layer.error(), undefined);
  worker.onmessage({ data: { key: [0, 0, 0], data: prepared(100), slot: 0 } });
  assert.equal(layer.error(), undefined);
  layer.free();
});

test('the same workers serve a layer\'s two packs, and each order says whose tile it is for', () => {
  const orders = [], worker = { postMessage: (order) => orders.push(order) };
  const layer = new topo.TopoLayer(head, '/main', [worker]);
  layer.add_overview(head, '/overview');
  assert.throws(() => layer.add_overview(head, '/overview'), /already has an overview/);
  // 400 pixels square round 173 E, 41.55 S, at zoom 16.
  const world = 512 * 2 ** 16, x = 353 / 360, y = 0.5 - Math.log(Math.tan(Math.PI / 4 - (41.55 * Math.PI) / 360)) / (2 * Math.PI);
  const camera = new Float64Array([world, 0, 200 - world * x, 0, world, 200 - world * y]);
  for (const over of [true, false]) {
    layer.set_overview(over);
    layer.expect(400, 400, camera);
  }
  assert.deepEqual(orders.map(({ key, url, offset, len, slot }) => [url, slot, key[0], offset, len]), [
    ['/overview', 1, 0, head.length, 40], ['/main', 0, 0, head.length, 40],
  ]);
  layer.free();
  assert.equal(worker.onmessage, null);
});
