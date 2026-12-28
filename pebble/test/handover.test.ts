// What the script gives Bushline's Library, through a watch that passes on what it can: "LINE" in docs/formats.md.
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { beforeEach, test } from 'node:test';
import { setTimeout as real } from 'node:timers';
import * as host from './host.ts';
import { at, DAWN, path, told, walkBody } from './walker.ts';
import { crc32, Reader, Writer } from '../common/phone/bytes.ts';
import { fromNztm } from '../common/phone/geo.ts';
import { Files } from '../common/phone/files.ts';
import { writeGpx } from '../common/phone/gpx.ts';
import { ASK, BY_APP, TELL, WALK } from '../common/phone/messages.ts';
import { Radio } from '../common/phone/radio.ts';
import { Store } from '../common/phone/store.ts';
import { writeWalk, type Point } from '../app/phone/fixes.ts';
import { Handover } from '../app/phone/handover.ts';
import { Routes } from '../app/phone/routes.ts';
import { Walks } from '../app/phone/walks.ts';

process.env.TZ = 'Pacific/Auckland';
// Enough apart for what the watch passes on to come before anybody tires of waiting for it.
const FASTER = 50;
(globalThis as any).setTimeout = (run: () => void, ms: number) => real(run, ms / FASTER);
const wait = (seconds: number) => new Promise<void>((done) => real(done, seconds * 1000 / FASTER));

interface Offer { id: number; kind: number; bytes: number; crc: number }
const offerOf = (body: Reader): Offer[] => {
  const all: Offer[] = [];
  while (body.left) all.push({ id: body.u32(), kind: body.u8(), bytes: body.u32(), crc: body.u32() });
  return all;
};

let hear: (type: number, body: Uint8Array) => void;
let passes: (body?: number[]) => boolean;      // whether the watch has nothing else to do. `body` is what the script says
let bushline: (body: Reader) => void;          // hears what is passed on
let sent: number;                              // lines that the script has sent

beforeEach(() => {
  host.forget();
  passes = () => true;
  bushline = () => {};
  sent = 0;
  let take: (event: object) => void;
  (globalThis as any).Pebble = {
    addEventListener: (name: string, f: any) => { if (name === 'appmessage') take = f; },
    sendAppMessage: ({ Type, Body }: { Type: number; Body: number[] }, done: () => void) => {
      done();
      if (Type !== TELL.line) return;
      sent++;
      if (!passes(Body)) return;
      // Both hear what the watch says.
      setTimeout(() => { hear(ASK.line | BY_APP, Uint8Array.from(Body)); bushline(new Reader(Uint8Array.from(Body))); }, 50);
    },
  };
  hear = (Type, body) => take({ payload: { Type, Room: 700, Body: [...body] } });
});


/** The script as main.ts has it, as far as this goes. */
function script() {
  const store = new Store(0);
  const radio: Radio = new Radio(() => new Uint8Array(0), {
    [ASK.walk]: (body) => { walks.told(body); handover.more(); },
    [ASK.line]: (body) => { handover.told(body); },
    [ASK.line | BY_APP]: (body) => { handover.passed(body); },
  });
  const walks = new Walks(store), routes = new Routes(radio, new Files(store, () => {}), store, walks, () => 0);
  const handover = new Handover(radio, store, walks, routes);
  return { walks, routes, handover };
}

function record(walks: Walks, started: number, seconds: number) {
  told(walks, WALK.on, started);
  for (let t = 0; t < seconds; t += 12) walks.saw(at(path(t), started + t), 500 + Math.round(20 * Math.sin(t / 300)));
}
const says = (what: number, about: number, from?: number, pieces?: number) => {
  const body = new Writer().u8(what).u32(about);
  if (pieces !== undefined) body.u32(from!).u8(pieces);
  if (passes()) hear(ASK.line, body.done());
};
const gpx = (name: string, metres: number) => writeGpx(name, Array.from({ length: metres / 50 }, (_, i) => ({ at: fromNztm(path(i * 50)), height: 300, time: null })));

/** A Bushline that takes all that it is offered, and asks again when it hears nothing for two seconds. */
function library(number: number) {
  const has = new Map<number, Uint8Array>(), partial = new Map<number, { offer: Offer; bytes: number[] }>();
  let offers: Offer[] = [], timer: ReturnType<typeof setTimeout>, pieces = 0, running = true, first = true, wanted = 0;
  const heard: Offer[][] = [];
  const again = (ask: () => void) => {
    clearTimeout(timer);
    if (!running) return;
    ask();
    timer = setTimeout(() => again(ask), 2000);
  };
  const next = () => {
    const offer = offers.find((one) => !has.has(one.id));
    if (!offer) {
      clearTimeout(timer);
      if (offers.length === 15) again(() => says(0, number));
      return;
    }
    const had = partial.get(offer.id);
    if (had?.offer.crc !== offer.crc) partial.set(offer.id, { offer, bytes: [] });
    again(() => { wanted = partial.get(offer.id)!.bytes.length; says(1, offer.id, wanted, 4); });
  };
  bushline = (body) => {
    if (!running) return;
    const what = body.u8();
    if (what === 0) {
      offers = offerOf(body);
      heard.push(offers);
      // What it has already it says again.
      for (const { id } of offers) if (has.has(id)) says(2, id);
      return next();
    }
    const id = body.u32(), from = body.u32(), had = partial.get(id);
    if (!had || from !== had.bytes.length) return;
    pieces++;
    had.bytes.push(...body.take(body.left));
    if (had.bytes.length < had.offer.bytes) {
      if (had.bytes.length >= wanted + 800) next();
      return;
    }
    const whole = Uint8Array.from(had.bytes);
    partial.delete(id);
    if (crc32(whole) !== had.offer.crc) return next();
    has.set(id, whole);
    says(2, id);
    next();
  };
  return {
    has, heard, partial, pieces: () => pieces,
    open: () => { running = true; again(() => says(0, number)); },
    close: () => { running = false; clearTimeout(timer); },
  };
}

test('Bushline takes the walks and routes that it lacks, as they are, through a watch that loses some of it', async () => {
  let seed = 7;
  for (const losing of [0, 0.1, 0.3]) {
    host.forget();
    const { walks, routes } = script(), bush = library(5);
    passes = () => (seed = (seed * 16807) % 2147483647) / 2147483647 >= losing;
    for (let day = 0; day < 3; day++) {
      record(walks, DAWN + day * 86400, 7200);
      told(walks, WALK.ended, DAWN + day * 86400, [7000 + day, 6900, 300, 280]);
    }
    const [route] = await routes.add(gpx('Ridge', 3000));
    // One without a line, and one that is under way, are not for Bushline.
    told(walks, WALK.ended, DAWN - 86400, [5, 5, 5, 5]);
    record(walks, DAWN + 4 * 86400, 600);
    const want = [2, 1, 0].map((day) => DAWN + day * 86400);
    bush.open();
    while (bush.has.size < 4) await wait(0.05);
    bush.close();
    await wait(3);
    assert.deepEqual(bush.heard[0].map(({ id, kind }) => [id, kind]), [...want.map((id) => [id, 0]), [route.id, 1]]);
    for (const id of want) assert.deepEqual(bush.has.get(id), walks.bytes(id));
    assert.deepEqual(bush.has.get(route.id), routes.bytes(route.id));
    if (losing) continue;
    // A script that starts anew knows what it has given, and the list is of the rest.
    const again = script();
    assert.deepEqual(again.routes.rows(true).map((row) => row.id), [DAWN - 86400]);
    assert.equal(again.routes.rows().length, 5);
    const later = library(5);
    later.open();
    await wait(3);
    assert.deepEqual(later.heard, [[]]);
    later.close();
    // Another installation has none of it.
    const other = library(6);
    other.open();
    while (other.has.size < 4) await wait(0.05);
    other.close();
  }
});

test('a long list goes over in parts, and a walk that ends is offered at once', async () => {
  const { walks } = script(), bush = library(5);
  for (let day = 0; day < 20; day++) {
    record(walks, DAWN + day * 86400, 300);
    hear(ASK.walk, walkBody(WALK.ended, DAWN + day * 86400));
  }
  await wait(3);
  assert.equal(sent, 0, 'nobody has asked');
  bush.open();
  while (bush.has.size < 20) await wait(0.05);
  assert.equal(bush.heard[0].length, 15);
  await wait(3);
  const before = sent;
  record(walks, DAWN + 30 * 86400, 300);
  hear(ASK.walk, walkBody(WALK.paused, DAWN + 30 * 86400));
  await wait(3);
  assert.equal(sent, before, 'it has not ended');
  hear(ASK.walk, walkBody(WALK.ended, DAWN + 30 * 86400));
  hear(ASK.walk, walkBody(WALK.ended, DAWN + 30 * 86400));
  while (bush.has.size < 21) await wait(0.05);
  assert.deepEqual(bush.heard[bush.heard.length - 1].map((offer) => offer.id), [DAWN + 30 * 86400]);
  bush.close();
});

test('a walk that ends is offered soon, though another is on its way or the script has just started', async () => {
  let { walks } = script();
  const bush = library(5), later = DAWN + 86400, last = DAWN + 2 * 86400;
  const comes = async (id: number) => { for (let i = 0; i < 400 && !bush.has.has(id); i++) await wait(0.05); return bush.has.has(id); };
  record(walks, DAWN, 30000);
  hear(ASK.walk, walkBody(WALK.ended, DAWN));
  bush.open();
  while (bush.pieces() < 6) await wait(0.05);
  // The watch is busy when it is told, and Bushline asks for more of the first before it is told again.
  let lost = 0;
  passes = (body) => body?.[0] !== 0 || lost++ > 0;
  record(walks, later, 3600);
  hear(ASK.walk, walkBody(WALK.ended, later));
  assert.ok(await comes(DAWN) && await comes(later));
  assert.ok(lost > 1);
  await wait(3);
  // Bushline has no reason to ask again.
  ({ walks } = script());
  record(walks, last, 3600);
  hear(ASK.walk, walkBody(WALK.ended, last));
  assert.ok(await comes(last));
  bush.close();
});

test('it goes on where it stopped, and a walk that has lost detail since is another', async () => {
  let { walks } = script();
  record(walks, DAWN, 50000);
  told(walks, WALK.ended, DAWN);
  const bush = library(5), half = async (most: number) => { while (bush.pieces() < most) await wait(0.05); bush.close(); await wait(2); };
  const whole = walks.bytes(DAWN)!, all = Math.ceil(whole.length / 200);
  assert.ok(all > 60, `${all} pieces`);
  bush.open();
  await half(20);
  // Both start anew, and none is sent twice.
  script();
  bush.open();
  await half(40);
  assert.ok(bush.partial.get(DAWN)!.bytes.length >= 8000);

  // Other walks come, and it is thinned. What is on its way is still what was offered, until the script stops.
  ({ walks } = script());
  bush.open();
  while (bush.pieces() < 45) await wait(0.05);
  for (let day = 1; walks.bytes(DAWN)!.length === whole.length; day++) {
    record(walks, DAWN + day * 86400, 50000);
    told(walks, WALK.ended, DAWN + day * 86400);
  }
  bush.open();
  await half(50);
  ({ walks } = script());
  const thin = walks.bytes(DAWN)!, before = bush.pieces();
  assert.ok(before < all && thin.length < whole.length * 0.6);
  walks.all().forEach(({ started }) => { if (started !== DAWN) walks.give(started); });
  bush.open();
  while (!bush.has.has(DAWN)) await wait(0.05);
  bush.close();
  assert.deepEqual(bush.has.get(DAWN), thin);
  assert.equal(bush.pieces() - before, Math.ceil(thin.length / 200), 'from its beginning');
});

test('what is no longer there is offered no more, and nobody is told for ever', async () => {
  const { walks } = script();
  const heard: number[][] = [];
  bushline = (body) => { heard.push([...body.take(Math.min(body.left, 9))]); };
  record(walks, DAWN, 7200);
  told(walks, WALK.ended, DAWN);
  says(1, DAWN, 0, 2);
  await wait(3);
  assert.equal(heard.length, 1, 'it offers first what it is asked for without that');
  assert.equal(heard[0][0], 0);
  says(1, DAWN, 200, 2);
  await wait(3);
  assert.deepEqual(heard.slice(1).map((body) => [body[0], new DataView(Uint8Array.from(body).buffer).getUint32(5, true)]), [[1, 200], [1, 400]]);
  says(1, DAWN, 1e6, 4);
  await wait(3);
  assert.equal(heard[3][0], 0, 'past its end');
  walks.remove(DAWN);
  says(1, DAWN, 0, 1);
  await wait(3);
  assert.deepEqual(heard.slice(4), [[0]]);
  // The watch never finds the time.
  passes = () => false;
  const before = sent;
  hear(ASK.line, new Writer().u8(0).u32(5).done());
  await wait(80);
  assert.equal(sent - before, 6);
});

// The same bytes are in the tests of the phone's app.
test('golden messages, and a golden walk', async () => {
  const link: { name: string; type: string; hex: string }[] = JSON.parse(readFileSync(new URL('golden/link.json', import.meta.url), 'utf8'));
  const golden = (name: string, type: number) => {
    const one = link.find((message) => message.name === name)!;
    assert.equal(parseInt(one.type, 16), type);
    return new Uint8Array(Buffer.from(one.hex, 'hex'));
  };
  const offer = golden('the script offers one walk', TELL.line);
  assert.deepEqual(offerOf(new Reader(offer.subarray(1))), [{ id: 1766965120, kind: 0, bytes: 100, crc: 0x12345678 }]);
  const { walks } = script(), heard: Uint8Array[] = [];
  bushline = (body) => { heard.push(body.take(body.left)); };
  record(walks, 1766965120, 7200);
  told(walks, WALK.ended, 1766965120);
  says(0, 5);
  await wait(3);
  hear(TELL.line & ~0x80, golden('Bushline asks the script for a piece', TELL.line | BY_APP));
  await wait(3);
  const whole = walks.bytes(1766965120)!;
  assert.deepEqual(offerOf(new Reader(heard[0].subarray(1))), [{ id: 1766965120, kind: 0, bytes: whole.length, crc: crc32(whole) }]);
  assert.equal(heard.length, 5);
  heard.slice(1).forEach((body, i) => {
    assert.deepEqual(body.subarray(0, 5), offer.map((byte, k) => k ? byte : 1).subarray(0, 5));
    assert.deepEqual(body.subarray(9), whole.subarray(200 + i * 200, 400 + i * 200));
  });

  // Paused after the third, whose height is not known, and then downhill.
  const points: Point[] = [
    { time: 1766965120, e: 1576480, n: 5174320, height: 612, starts: true },
    { time: 1766965132, e: 1576493, n: 5174331, height: 615, starts: false },
    { time: 1766965150, e: 1576488, n: 5174352, height: null, starts: false },
    { time: 1766965750, e: 1576690, n: 5174140, height: 590, starts: true },
    { time: 1766965763, e: 1576701, n: 5174122, height: 583, starts: false },
    { time: 1766965824, e: 1576701, n: 5174122, height: 583, starts: false },
  ];
  const walk = { name: 'Ōtira Valley Track, Mon 29 Dec', metres: 68, seconds: 43, climb: 3, descent: 7 };
  const file = new URL('golden/given.json', import.meta.url);
  const text = `{"walk": {
  "name": ${JSON.stringify(walk.name)}, "metres": ${walk.metres}, "seconds": ${walk.seconds}, "climb": ${walk.climb}, "descent": ${walk.descent},
  "points": [
${points.map(({ time, e, n, height, starts }) => '    ' + JSON.stringify([time, e, n, height, starts])).join(',\n')}
  ],
  "hex": "${Buffer.from(writeWalk({ started: points[0].time, ...walk }, points)).toString('hex')}"
}}
`;
  if (process.env.GOLDEN) writeFileSync(file, text);
  assert.equal(readFileSync(file, 'utf8'), text);
});
