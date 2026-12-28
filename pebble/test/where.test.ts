import assert from 'node:assert/strict';
import { beforeEach, mock, test } from 'node:test';
import * as host from './host.ts';
import { Reader } from '../common/phone/bytes.ts';
import { Files } from '../common/phone/files.ts';
import { SORRY, TELL, WHERE } from '../common/phone/messages.ts';
import type { Radio } from '../common/phone/radio.ts';
import { Store } from '../common/phone/store.ts';
import { Where, type Place } from '../common/phone/where.ts';

(globalThis as any).ORIGIN = '';
const START = 1_800_000_000;
type Coords = Partial<Position['coords']>;

/** A phone's location, and what the watch is told: the seconds of each message's fixes, or why there are none. */
let give: (coords?: Coords) => void, fail: (message: string) => void, watches: number[], told: (number[] | string)[];
const radio = { send: async (type: number, body: Uint8Array) => {
  const read = new Reader(body), times: number[] = [];
  if (type === TELL.sorry) return told.push(`sorry ${body[1]}`);
  for (; read.left; read.take(16)) times.push((read.take(8), read.u32()) - START);
  told.push(times);
} } as unknown as Radio;

const settle = () => new Promise((resolve) => setImmediate(resolve));
/** In real milliseconds, each of which passes for a second. */
const pass = (seconds: number) => new Promise((resolve) => setTimeout(resolve, seconds * 1000));

beforeEach(() => {
  host.forget();
  mock.timers.reset();
  mock.timers.enable({ apis: ['Date'], now: START * 1000 });
  told = [];
  watches = [];
  const start = (take: any, failed: any) => {
    give = (coords) => take({ coords: { latitude: -44.7, longitude: 168.2, accuracy: 8, altitude: 700, ...coords } });
    fail = (message) => failed({ message });
  };
  Object.defineProperty(globalThis, 'navigator', { configurable: true, value: { geolocation: {
    watchPosition: (take: any, failed: any, { frequency }: { frequency: number }) => { start(take, failed); return watches.push(frequency); },
    getCurrentPosition: start,
    clearWatch: () => {},
  } } });
});

const height = async (p: Place) => p.height;
/** One a second, as an iPhone gives them. */
async function seconds(count: number, coords: (i: number) => Coords = (i) => ({ latitude: -44.7 - i / 1e4 })) {
  for (let i = 0; i < count; i++) {
    give(coords(i));
    await settle();
    mock.timers.tick(1000);
  }
}

test('a signal that carries nothing does not hold up a position', async () => {
  const store = new Store(1e6), file = { url: '/x', headBytes: 100 };
  store.set('watch', { files: { map: file, heights: file }, etag: null, checked: Date.now() });
  host.serve(() => 'silence');
  const files = new Files(store, () => {});
  new Where(radio, (p) => files.height(p)).ask(WHERE.live, 3);
  give();
  await pass(5);
  assert.deepEqual(told, [[0]]);
});

test('positions go in the order they came', async () => {
  const waits = [5, 0, 1], seen: number[] = [];
  new Where(radio, async () => { await pass(waits.shift()!); return 1; }, (p) => { seen.push(p.time - START); }).ask(WHERE.live, 1);
  await seconds(3);
  await pass(15);
  assert.deepEqual(told, [[0], [1], [2]]);
  assert.deepEqual(seen, [0, 1, 2]);
});

test('no more positions than were asked for, and two to a message when nobody looks', async () => {
  const where = new Where(radio, height);
  where.ask(WHERE.live, 3);
  await seconds(10);
  assert.deepEqual(told, [[0], [1], [4], [7]]);
  told = [];
  where.ask(WHERE.live, 12);
  await seconds(40);
  assert.deepEqual(told, [[10, 11], [22, 33]]);
  // Looked at again, before the second of a pair.
  where.ask(WHERE.live, 3);
  await seconds(1);
  assert.deepEqual(told.slice(2), [[44], [50]]);
});

test('asked the same again, it goes on, and passes what it holds', async () => {
  const where = new Where(radio, height);
  where.ask(WHERE.live, 12);
  where.ask(WHERE.live, 12);
  await seconds(1);
  assert.deepEqual([watches, told], [[12000], []]);
  where.ask(WHERE.live, 12);
  await settle();
  assert.deepEqual([watches, told], [[12000], [[0]]]);
  // But one that has failed begins again, and says once more that it cannot.
  fail('Location permission not granted');
  where.ask(WHERE.live, 12);
  fail('Location permission not granted');
  assert.deepEqual([watches, told.slice(1)], [[12000, 12000], [`sorry ${SORRY.noPermission}`, `sorry ${SORRY.noPermission}`]]);
  where.stop();
});

test('one good position: the first and each clearly better, until it is good enough', async () => {
  new Where(radio, height).ask(WHERE.once, 0);
  await seconds(8, (i) => ({ latitude: -44.7 - i / 1e4, accuracy: [90, 95, 80, 60, 50, 40, 20, 10][i] }));
  assert.deepEqual(told, [[0], [3], [5], [6]]);
});

test('a phone that says no is asked again, and the watch is told once', async () => {
  const where = new Where(radio, height);
  where.ask(WHERE.live, 30);
  fail('Location not available, no suitable provider found');
  assert.equal(watches.length, 1);
  await pass(20);
  fail('Location not available, no suitable provider found');
  assert.deepEqual([watches, told], [[30000, 30000], [`sorry ${SORRY.noPermission}`]]);
  where.ask(WHERE.live, 3);
  await pass(20);
  assert.deepEqual(watches, [30000, 30000, 3000]);
  // Nor is a search that found none said to have none for another reason.
  where.ask(WHERE.once, 0);
  fail('Location permission not granted');
  await pass(60);
  assert.deepEqual(told.slice(1), [`sorry ${SORRY.noPermission}`]);
});

test('a position that does not say how good it is is not a good one, and one below 0 is none', async () => {
  let accuracy: number[] = [];
  new Where(radio, height, (p) => { accuracy.push(p.accuracy); }).ask(WHERE.once, 0);
  await seconds(3, (i) => ({ latitude: -44.7 - i / 1e4, accuracy: [-1, null, 30][i] as number }));
  assert.deepEqual([told, accuracy], [[`sorry ${SORRY.noFix}`, [1], [2]], [100, 30]]);
});

test('the position an iPhone kept from the last time has the time of then, and does not end a search', async () => {
  const where = new Where(radio, height);
  where.ask(WHERE.once, 0);
  await seconds(1);
  mock.timers.tick(3_599_000);
  where.ask(WHERE.once, 0);
  await seconds(2, (i) => ({ latitude: -44.7 - i / 1e4, accuracy: 8 + i }));
  assert.deepEqual(told, [[0], [0], [3601]]);
});
