import assert from 'node:assert/strict';
import { test } from 'node:test';
import { existsSync, readFileSync } from 'node:fs';

const wasm = new URL('../src/topo/pkg/topo_net_web_bg.wasm', import.meta.url);
const skip = existsSync(wasm) ? false : 'build pnpm topo first';

/** A network file of tiles 16 km wide, in steps of half a metre, with the given tiles: column, row and bytes. */
function header(tiles: [number, number, number][]) {
  const varint = (v: number): number[] => v < 128 ? [v] : [v & 127 | 128, ...varint(v >> 7)];
  const zigzag = (v: number) => varint(v < 0 ? -2 * v - 1 : 2 * v);
  const quantum = new Uint8Array(new Float64Array([0.5]).buffer);
  let last = [0, 0];
  const list = tiles.flatMap(([x, y, bytes]) => {
    const step = [...zigzag(x - last[0]), ...zigzag(y - last[1]), ...varint(bytes)];
    last = [x, y];
    return step;
  });
  const body = [...varint(1), ...quantum, ...varint(32000), 0, 0, ...varint(tiles.length), ...list];
  const file = new Uint8Array(12 + body.length);
  file.set(new TextEncoder().encode('TOPONETW'));
  new DataView(file.buffer).setUint32(8, file.length, true);
  file.set(body, 12);
  return file;
}

async function load() {
  const module = await import('../src/topo/pkg/topo_net_web.js');
  await module.default({ module_or_path: await WebAssembly.compile(readFileSync(wasm)) });
  return module.WalkSession;
}

test('a walk session answers, asks for tiles and refuses with errors', { skip }, async () => {
  const WalkSession = await load();
  assert.throws(() => new WalkSession(new Uint8Array(40)), Error);
  assert.throws(() => new WalkSession(header([]).subarray(0, 20)), Error);

  // Nothing mapped: the way is one straight run between the points.
  const empty = new WalkSession(header([]));
  assert.equal(empty.step(), undefined);
  empty.begin(175.5, -40.5, 175.6, -40.5);
  const way = empty.step()!;
  const v = new DataView(way.buffer, way.byteOffset);
  assert.deepEqual([way[0], way[1], v.getUint32(10, true)], [1, 0, 1]);
  assert.ok(Math.abs(v.getFloat64(2, true) - 8480) < 20, String(v.getFloat64(2, true)));
  assert.equal(empty.step(), undefined);
  assert.equal(empty.snap(175.5, -40.5, 50)[1], 0);

  // One tile, which holds the point: it is asked for by number and place in the file.
  const file = header([[113, 344, 77]]);
  const session = new WalkSession(file);
  const asked = session.snap(175.5, -40.5, 50);
  const a = new DataView(asked.buffer, asked.byteOffset);
  assert.deepEqual([asked.length, asked[0], a.getUint32(1, true), a.getUint32(5, true)], [21, 0, 1, 0]);
  assert.deepEqual([a.getBigUint64(9, true), a.getUint32(17, true)], [BigInt(file.length), 77]);
  assert.throws(() => session.insert(0, new Uint8Array(77)), Error);
  assert.throws(() => session.insert(1, new Uint8Array(77)), Error);
  // An error leaves both sessions as they were.
  assert.deepEqual(session.snap(175.5, -40.5, 50), asked);
  assert.equal(empty.snap(175.5, -40.5, 50)[0], 2);

  session.free();
  session.free();
  assert.throws(() => session.step(), Error);
  empty.free();
});
