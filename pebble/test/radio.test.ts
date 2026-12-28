// The phone script beside Bushline's own app: both hear all that the watch says.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { beforeEach, test } from 'node:test';
import * as host from './host.ts';
import { ASK, BY_APP, ROUTE, SORRY, TELL } from '../common/phone/messages.ts';
import { Writer } from '../common/phone/bytes.ts';
import { Radio } from '../common/phone/radio.ts';
import { readKeys, sendTiles } from '../common/phone/tiles.ts';
import type { GridPack } from '../common/phone/pack.ts';

type Message = { Type: number; Body: number[] };
let hear: (type: number, body?: Iterable<number>) => void, told: Message[], pass: (() => void)[];
const types = () => told.map((message) => message.Type);
beforeEach(() => {
  host.forget();
  told = [];
  pass = [];
  let take: (event: object) => void;
  (globalThis as any).Pebble = {
    addEventListener: (name: string, f: any) => { if (name === 'appmessage') take = f; },
    sendAppMessage: (message: Message, done: () => void) => {
      told.push(message);
      pass.push(done);
    },
  };
  hear = (Type, Body = []) => take({ payload: { Type, Room: 700, Body: [...Body] } });
});
const rest = async () => { for (let i = 0; i < 50; i++) await Promise.resolve(); };
/** The watch has taken the message that is on its way. */
const landed = async () => { pass.shift()!(); await rest(); };

/** A script that only sends tiles, from a map whose every block is this one. */
function tiles(block: Uint8Array[] | null): Radio {
  const map = Promise.resolve({ block: async () => { if (block) return block; throw new Error('no signal'); } } as unknown as GridPack<Uint8Array[]>);
  const radio: Radio = new Radio(() => new Uint8Array(0), {
    [ASK.tiles]: (body) => { sendTiles(radio, map, readKeys(body), TELL.tiles); },
    [ASK.keep]: (body) => { sendTiles(radio, map, readKeys(body), TELL.keep); },
  });
  return radio;
}
const row = (count: number) => {
  const keys = new Writer();
  for (let i = 0; i < count; i++) keys.u8(1).u16(i).u16(0);
  return keys.done();
};

test('what the watch asks of the app is the app\'s to answer', async () => {
  tiles(Array.from({ length: 16 }, () => new Uint8Array(9)));
  hear(ASK.tiles | BY_APP, row(3));
  await rest();
  assert.deepEqual(types(), []);
  hear(ASK.tiles, row(3));
  await rest();
  assert.deepEqual(types(), [TELL.tiles]);
  await landed();
  hear(ASK.hello);
  await rest();
  assert.deepEqual(types(), [TELL.tiles, TELL.ready], 'a hello is for anyone');
});

test('tiles stop when the watch turns to the app, and those to keep go on', async () => {
  tiles(Array.from({ length: 16 }, () => new Uint8Array(600)));
  hear(ASK.tiles, row(8));
  await rest();
  await landed();
  hear(ASK.keep, row(3));
  await rest();
  hear(ASK.tiles | BY_APP, row(8));
  const before = types().filter((type) => type === TELL.tiles).length;
  while (pass.length) await landed();
  assert.equal(before, 2);
  assert.equal(types().filter((type) => type === TELL.tiles).length, before);
  assert.equal(types().filter((type) => type === TELL.keep).length, 3);
  assert.ok(!types().includes(TELL.sorry));
});

test('an answer that was being worked out is not sent', async () => {
  const radio = tiles(null);
  hear(ASK.keep, row(2));
  hear(ASK.keep | BY_APP, row(2));
  await rest();
  assert.deepEqual(types(), [], 'nor that there is none');
  radio.send(TELL.fix, new Uint8Array(28));
  await rest();
  assert.deepEqual(types(), [TELL.fix], 'and other things are');
  await landed();
  hear(ASK.keep, row(2));
  await rest();
  assert.deepEqual(told[1], { Type: TELL.sorry, Body: [ASK.keep, SORRY.noNetwork] }, 'until it is asked again');
});

test('a route or a word asked of the app leaves what the script is asked for alone', async () => {
  const radio = tiles(null);
  hear(ASK.route, [ROUTE.walk, 7, 0, 0, 0]);
  hear(ASK.route | BY_APP, [ROUTE.phone, 9, 0, 0, 0]);
  hear(ASK.phone | BY_APP, [0, 0, 0, 0, 0]);
  radio.send(TELL.route, new Uint8Array(60));
  await rest();
  assert.deepEqual(types(), [TELL.route]);
});

// The same bytes are in link_test.c, and in the tests of the phone's app.
test('golden messages', async () => {
  const golden: { type: string; hex: string }[] = JSON.parse(readFileSync(new URL('golden/link.json', import.meta.url), 'utf8'));
  const [ready, ask, answer, lacks] = golden.map(({ type, hex }) => ({ type: parseInt(type, 16), body: Buffer.from(hex, 'hex') }));
  assert.deepEqual([ready.type, ask.type, answer.type, lacks.type], [TELL.ready | BY_APP, ASK.tiles | BY_APP, TELL.tiles | BY_APP, TELL.sorry | BY_APP]);
  assert.equal(ready.body.readUInt32LE(1), 0x12345678);
  assert.equal(ready.body.readUInt32LE(5), 1 << ASK.tiles | 1 << ASK.keep);
  // Asked the same, the script answers the same, less the bit.
  const block = Array.from({ length: 16 }, () => new Uint8Array(0));
  block[(6163 & 3) * 4 + (2382 & 3)] = new Uint8Array([0xaa, 0xbb, 0xcc]);
  tiles(block);
  hear(ask.type, ask.body);
  await rest();
  assert.deepEqual(types(), []);
  hear(ask.type & ~BY_APP, ask.body);
  await rest();
  assert.deepEqual(told, [{ Type: answer.type & ~BY_APP, Body: [...answer.body] }]);
  tiles(null);
  hear(ask.type & ~BY_APP, ask.body);
  await rest();
  assert.deepEqual(told[1], { Type: lacks.type & ~BY_APP, Body: [...lacks.body] });
});
