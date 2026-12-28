import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { beforeEach, mock, test } from 'node:test';
import * as host from './host.ts';
import { crc32, fromBase64, utf8 } from '../common/phone/bytes.ts';
import { Files } from '../common/phone/files.ts';
import { Store } from '../common/phone/store.ts';
import type { Place } from '../common/phone/where.ts';

(globalThis as any).ORIGIN = '';
const DAY = 86400000, WATCH = '/topo/watch.json';
const golden = (name: string) => readFileSync(new URL('golden/' + name, import.meta.url));
const pack = new Uint8Array(golden('heights.tpk')), [E, N, METRES] = JSON.parse(golden('heights.json').toString())[0] as number[];
const HEIGHTS = { url: '/heights-1.tpk', headBytes: new DataView(pack.buffer).getUint32(12, true) };
// The base is for a phone app: it does no harm here.
const list = (map: string) => ({ map: { url: map, headBytes: 1 }, heights: HEIGHTS, base: { url: `${map}-base`, headBytes: 1 } });
const mapOf = (map: string) => crc32(utf8(map));
const at = (e: number, height: number | null, accuracy = 8): Place => ({ e, n: N, lon: 0, lat: 0, accuracy, height, speed: null, course: null, time: 0 });

/** The server, with `map` as its newest. */
const serve = (map: string) => host.serve((url, { Range }) => {
  if (url === WATCH) return { status: 200, body: JSON.stringify(list(map)) };
  const [first, last] = Range.slice(6).split('-').map(Number);
  return { status: 206, body: pack.subarray(first, last + 1) };
});
const asked = (url: string) => host.asked.filter((one) => one.url === url).length;
/** In real milliseconds, each of which passes for a second. */
const pass = (seconds: number) => new Promise((resolve) => setTimeout(resolve, seconds * 1000));
beforeEach(() => { host.forget(); mock.timers.reset(); });

test('a list that makes no sense is no answer, and is not kept', async () => {
  for (const body of ['{}', 'null', '{"error":"x"}', '{"map":{"url":"/m"}}']) {
    host.serve(() => ({ status: 200, body }));
    await assert.rejects(new Files(new Store(1e6), () => {}).map());
    assert.equal(new Files(new Store(1e6), () => {}).mapId(), 0);
    host.kept.set('doc/watch', `{"files":${body},"checked":${Date.now()}}`);
    assert.equal(new Files(new Store(1e6), () => {}).mapId(), 0);
  }
});

test('the list is checked once a day, in one session too, and whatever the clock has done', async () => {
  mock.timers.enable({ apis: ['Date'], now: 400 * DAY });
  let changes = 0;
  serve('/m1');
  const files = new Files(new Store(1e6), () => { changes++; });
  await files.map();
  mock.timers.setTime(0);
  for (const [day, map] of [[0, '/m1'], [0.5, '/m2'], [1.1, '/m2'], [2.2, '/m2']] as const) {
    mock.timers.setTime(day * DAY);
    serve(map);
    await files.map();
    await files.map();
    assert.equal(asked(WATCH), day === 0.5 ? 0 : 1, `day ${day}`);
  }
  assert.equal(files.mapId(), mapOf('/m2'));
  assert.equal(changes, 2);
});

test('an old list serves when the signal carries nothing', async () => {
  new Store(1e6).set('watch', { files: list('/m1'), etag: null, checked: Date.now() - 2 * DAY });
  host.serve(() => 'silence');
  const files = new Files(new Store(1e6), () => {});
  await Promise.race([files.map().then(() => files.map()), pass(10).then(() => assert.fail('over 10 s'))]);
});

test('a way over the tracks can be found again with no signal', async () => {
  const { reads, walks: [{ from, to, km }] } = JSON.parse(golden('network.json').toString());
  host.serve((url, { Range }) => url === '/topo/network.json' ? { status: 200, body: '{"url":"/n"}' } : { status: 206, body: fromBase64(reads[Range.slice(6)]) });
  for (let run = 0; run < 2; run++) {
    const walk = await (await new Files(new Store(3e6), () => {}).network()).routeBetween(from, to);
    assert.equal((walk.metres / 1000).toFixed(2), km.toFixed(2));
    host.serve(() => null);
  }
});

test('without the ground, a height is the phone\'s less what it was over the ground', async () => {
  serve('/m1');
  let files: Files;
  const open = async () => {
    files = new Files(new Store(1e6), () => {});
    // To unpack a block takes longer here than a position waits.
    await (await files.heights()).heightAt(E, N);
  };
  const near = async (p: Place, metres: number | null) => {
    const height = await files.height(p);
    assert.ok(metres === null ? height === null : Math.abs(height! - metres) < 1, `${height} for ${metres}`);
  };
  await open();
  await near(at(E, METRES + 25), METRES);
  await near(at(E, METRES + 300, 900), METRES); // a rough position says nothing of the difference
  host.serve(() => null);
  await near(at(E - 8000, 725), 700);
  await pass(10);
  await near(at(E - 8000, null), null);
  // One that is known is still looked up, by the next script too, and the server is left alone.
  assert.equal(asked(HEIGHTS.url), 2);
  await near(at(E, null), METRES);
  assert.equal(asked(HEIGHTS.url), 2);
  await open();
  await near(at(E, null), METRES);
  await near(at(E - 8000, 725), 700);
  host.forget();
  files = new Files(new Store(1e6), () => {});
  await near(at(E, 725), null);
});
