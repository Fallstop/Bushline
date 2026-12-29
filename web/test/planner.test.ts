import assert from 'node:assert/strict';
import { test } from 'node:test';
import { open } from 'node:fs/promises';
import { existsSync, readFileSync } from 'node:fs';
import { distance, type LngLat } from '../src/lib/geo.ts';
import { direct, direction, indexOf, measure, summary } from '../src/planner/model.ts';
import { follow, snap } from '../src/planner/network.ts';

const a: LngLat = [176.0691, -38.6239], b: LngLat = [176.07032, -38.685];
const p = process.env.BUSHLINE_NETWORK;
const wasm = new URL('../src/topo/pkg/topo_net_web_bg.wasm', import.meta.url);
test('actual network routes between Wairakei and Taupō, reuses tiles and respects coordinate order',
  { skip: !p || !existsSync(wasm) ? 'set BUSHLINE_NETWORK and build pnpm topo for the national test' : false }, async () => {
    const { default: init, WalkSession } = await import('../src/topo/pkg/topo_net_web.js');
    await init({ module_or_path: readFileSync(wasm) });
    const file = await open(p!);
    let reads = 0;
    async function read(offset: number, count: number) {
      const buf = Buffer.alloc(count);
      const out = await file.read(buf, 0, count, offset);
      assert.equal(out.bytesRead, count);
      reads++;
      return buf;
    }
    try {
      const head = await read(0, 65536);
      const network = new WalkSession(head.readUInt32LE(8) > head.length ? await read(0, head.readUInt32LE(8)) : head);
      const start = await snap(network, read, { at: a });
      const end = await snap(network, read, { at: b });
      assert.ok(distance(a, start) < 36 && distance(b, end) < 36);
      const leg = await follow(network, read, start, end);
      assert.ok(leg.runs.some((r) => r.kind === 'road'));
      assert.ok(distance(start, leg.runs[0].line[0]) < 2);
      assert.ok(distance(end, leg.runs.at(-1)!.line.at(-1)!) < 2);
      const profile = summary([leg]);
      assert.ok(profile.metres > 6500 && profile.metres < 20000, String(profile.metres));
      assert.ok(profile.straight < profile.metres * 0.25);
      const n = reads;
      assert.deepEqual(await follow(network, read, start, end), leg);
      assert.equal(reads, n);
      network.free();
    } finally { await file.close(); }
  });

test('gaps never contribute to distance or climb and measurement uses true north', () => {
  const c: LngLat = [174.9, -41.3], d: LngLat = [174.9, -41.2];
  const legs = [{ runs: [
    { kind: 'imported' as const, line: [a,b], metres: measure([a,b]), ele: [300,400] },
    { kind: 'imported' as const, line: [c,d], metres: measure([c,d]), breakBefore: true, ele: [600,590] },
  ] }];
  const stats = summary(legs);
  assert.equal(stats.metres, distance(a,b) + distance(c,d));
  assert.equal(stats.climb, 100); assert.equal(stats.descent, 10);
  assert.equal(direction(c,d), '000° true · N');
  assert.equal(direction(d,c), '180° true · S');
  assert.equal(summary([direct(a,b,true)]).failed, true);
  assert.deepEqual(indexOf({ type:'route', name:'Hike', id:'x', updated:1, points:[], legs, follow:false }),
    { type:'route', name:'Hike', id:'x', updated:1, bounds:stats.bounds, metres:stats.metres, source:undefined });
});

test('bad wire lengths fail without accepting a partial route', async () => {
  const engine = { begin() {}, insert() {}, step: () => new Uint8Array([0,255,255,255,255]), snap: () => new Uint8Array([2, 1]) };
  const read = async () => { throw new Error('unexpected read'); };
  await assert.rejects(follow(engine, read, a, b), /Invalid tile list/);
  await assert.rejects(snap(engine, read, { at: a }), RangeError);
});

test('a search goes on with each tile that comes and fetches none twice', async () => {
  const held = new Set<number>(), log: string[] = [], slow = Promise.withResolvers<void>();
  const need = (tiles: number[]) => new Uint8Array(new Uint32Array(tiles.flatMap(id => [id, id * 100, 0, 9])).buffer);
  // It wants tile 1 and may want 2, then wants 3, then has its way without the slow 2: nothing followed, 0 metres, 0 runs.
  const engine = { begin() {}, insert(id: number) { held.add(id); }, snap: () => undefined!, step() {
    log.push([...held].join());
    if (held.has(3)) return new Uint8Array(14).fill(1, 0, 1);
    const tiles = held.has(1) ? [2, 3] : [1, 2];
    return new Uint8Array([0, tiles.length, 0, 0, 0, ...need(tiles)]);
  } };
  const reads: number[] = [];
  const read = async (offset: number) => { reads.push(offset); if (offset === 200) await slow.promise; return new Uint8Array(9); };
  assert.deepEqual(await follow(engine, read, a, b), direct(a, b));
  assert.deepEqual(reads, [100, 200, 300]);
  assert.deepEqual(log, ['', '1', '1,3']);
  // One that comes after the answer is kept for the next search.
  slow.resolve();
  await new Promise(setImmediate);
  assert.ok(held.has(2));
});

test('a tile that only might be needed can fail to come', async () => {
  const held = new Set<number>(), reads: number[] = [];
  const need = (tiles: number[]) => new Uint8Array([0, tiles.length, 0, 0, 0,
    ...new Uint8Array(new Uint32Array(tiles.flatMap(id => [id, id * 100, 0, 9])).buffer)]);
  /** The way goes through the tiles in order, and all of them are asked for from the start. */
  const through = (tiles: number[]) => ({ begin() {}, insert(id: number) { held.add(id); }, snap: () => undefined!, step() {
    const left = tiles.filter(id => !held.has(id));
    return left.length ? need(left) : new Uint8Array(14).fill(1, 0, 1);
  } });
  let gone = new Set<number>();
  const read = async (offset: number) => {
    reads.push(offset);
    if (gone.has(offset)) throw new Error('Topo range not saved');
    return new Uint8Array(9);
  };
  // 2 and 3 do not come. The search goes on with 1, and asks for 2 again now that it needs it: this time it is there.
  gone = new Set([200, 300]);
  const back = async (offset: number) => {
    const block = read(offset);
    if (offset === 100) await block.then(() => { gone = new Set(); });
    return block;
  };
  assert.deepEqual(await follow(through([1, 2, 3]), back, a, b), direct(a, b));
  assert.deepEqual(reads, [100, 200, 300, 200, 300]);
  // One that is needed and does not come twice leaves no way, and is not asked for for ever.
  held.clear(); reads.length = 0;
  gone = new Set([200, 300]);
  await assert.rejects(follow(through([1, 2, 3]), read, a, b), /not saved/);
  assert.deepEqual(reads, [100, 200, 300, 200]);
});

test('a leg that is no longer wanted leaves the search to the next one', async () => {
  // One tile more each time, numbered 7, at byte 64 of the file, 9 bytes long.
  const more = new Uint8Array([0, 1,0,0,0, 7,0,0,0, 64,0,0,0, 0,0,0,0, 9,0,0,0]);
  let steps = 0, begun = 0, wanted = true;
  const engine = { begin() { begun++; }, insert() {}, step() { steps++; return more; }, snap: () => more };
  const read = async () => { if (steps === 3) wanted = false; return new Uint8Array(9); };
  await assert.rejects(follow(engine, read, a, b, () => wanted), /No longer wanted/);
  assert.equal(steps, 3);
  await assert.rejects(follow(engine, read, a, b, () => wanted), /No longer wanted/);
  assert.equal(begun, 1);
});

import { docTrip, retained } from '../src/planner/docTrip.ts';
test('a DOC loop keeps two distinct directions, flags and intermediate vertices when reversed', () => {
  const line: LngLat[] = [a,b,[176.0500,-38.6382],a];
  const track = docTrip('one','Circuit',[line],true,true)!;
  assert.equal(track.legs.length,2);
  const controls = track.points.map((p, anchor) => ({ ...p, anchor }));
  const [start, mid, end] = controls;
  assert.ok(track.legs.every(l => l.runs.every(r => r.closed && r.kind === 'route')));
  const first = retained(track, end, mid)!;
  const second = retained(track, mid, start)!;
  assert.deepEqual(first.runs[0].line.concat(second.runs[0].line.slice(1)), line.slice().reverse());
  assert.equal(retained(track, start, { at: b }), undefined);
  assert.equal(retained(track, start, { anchor: 1, at: [170,-40] }), undefined);
});

test('saved DOC pieces and gaps reverse separately without drawing a connecting line', () => {
  const c: LngLat = [173,-41], d: LngLat = [173.02,-41];
  const track = docTrip('two','Sections',[[a,b],[c,d]])!;
  const reverse = retained(track, { anchor: 1, at: d }, { anchor: 0, at: a })!;
  assert.deepEqual(reverse.runs.map(r => r.line),[[d,c],[b,a]]);
  assert.deepEqual(reverse.runs.map(r => r.breakBefore),[false,true]);
  assert.equal(summary([reverse]).metres, distance(c,d)+distance(a,b));
});
