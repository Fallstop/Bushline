import assert from 'node:assert/strict';
import { test } from 'node:test';
import './host.ts';
import { Reader } from '../common/phone/bytes.ts';
import { ASK, TELL } from '../common/phone/messages.ts';
import type { GridPack } from '../common/phone/pack.ts';
import type { Radio } from '../common/phone/radio.ts';
import { sendTiles, type TileKey } from '../common/phone/tiles.ts';

const keys = (from: number, count: number): TileKey[] => Array.from({ length: count }, (_, i) => ({ level: 1, x: (from + i) * 4, y: 8 }));
const block = (length: number) => Array.from({ length: 16 }, () => new Uint8Array(length));

/** A map whose blocks come when they are let, and a watch that takes everything. */
function setUp(answer: (x: number) => Promise<Uint8Array[] | null>) {
  const loads: number[] = [], sent: { type: number; xs: number[] }[] = [];
  const map = Promise.resolve({ block: (_: number, x: number) => { loads.push(x); return answer(x); } } as unknown as GridPack<Uint8Array[]>);
  const radio = { most: 1000, send: async (type: number, body: Uint8Array) => {
    assert.ok(body.length <= 1000);
    const read = new Reader(body), xs: number[] = [];
    if (type === TELL.sorry) xs.push(read.u8());
    else while (read.left) {
      read.u8();
      xs.push(read.u16() / 4);
      read.u16();
      read.take(read.u16());
    }
    sent.push({ type, xs });
    return true;
  } } as unknown as Radio;
  return { loads, sent, map, radio };
}

test('tiles go in the order they were asked for, as many to a message as fit', async () => {
  const { map, radio, sent } = setUp(async () => block(300));
  await sendTiles(radio, map, keys(0, 7));
  assert.deepEqual(sent, [[0, 1, 2], [3, 4, 5], [6]].map((xs) => ({ type: TELL.tiles, xs })));
});

test('what cannot be had is left out, and said once at the end', async () => {
  const { map, radio, sent } = setUp(async (x) => { if (x === 1) throw new Error('no network'); return block(300); });
  await sendTiles(radio, map, keys(0, 3), TELL.keep);
  assert.deepEqual(sent, [{ type: TELL.keep, xs: [0, 2] }, { type: TELL.sorry, xs: [ASK.keep] }]);
});

test('a request takes the place of the one before it, but not of one of the other type', async () => {
  const waiting: (() => void)[] = [];
  const { map, radio, sent, loads } = setUp((x) => x < 100 ? new Promise((done) => waiting.push(() => done(block(300)))) : Promise.resolve(block(300)));
  const old = sendTiles(radio, map, keys(0, 16)), kept = sendTiles(radio, map, keys(200, 2), TELL.keep);
  await sendTiles(radio, map, keys(100, 2));
  waiting.forEach((come) => come());
  await Promise.all([old, kept]);
  assert.deepEqual(sent.map((s) => s.xs).sort(), [[100, 101], [200, 201]]);
  assert.equal(loads.filter((x) => x < 100).length, 8, 'half of it was never loaded');
});

test('tiles that are here do not wait for one that hangs', async () => {
  let come = () => {};
  const { map, radio, sent } = setUp((x) => x === 1 ? new Promise((done) => { come = () => done(block(300)); }) : Promise.resolve(block(300)));
  const sending = sendTiles(radio, map, keys(0, 12));
  while (sent.length < 4) await new Promise((resolve) => setTimeout(resolve, 1000));
  assert.deepEqual(sent.map((s) => s.xs), [[0, 2, 3], [4, 5, 6], [7, 8, 9], [10, 11]]);
  come();
  await sending;
  assert.deepEqual(sent[4].xs, [1]);
});
