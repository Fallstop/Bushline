import assert from 'node:assert/strict';
import { beforeEach, mock, test } from 'node:test';
import * as host from './host.ts';
import { Reader, Writer } from '../common/phone/bytes.ts';
import { distance, fromNztm, toNztm, type EN } from '../common/phone/geo.ts';
import { readGpx } from '../common/phone/gpx.ts';
import { WALK } from '../common/phone/messages.ts';
import { Store } from '../common/phone/store.ts';
import type { Place } from '../common/phone/where.ts';
import { Walks } from '../app/phone/walks.ts';

process.env.TZ = 'Pacific/Auckland';
const DAWN = Date.UTC(2026, 11, 26, 18) / 1000; // Sunday 27 December, 7 in the morning
const FLATS: EN = [1221096, 5036386];

beforeEach(host.forget);

const told = (walks: Walks, state: number, started: number, figures = [0, 0, 0, 0]) => walks.told(new Reader(
  new Writer().u8(state).u32(started).u32(figures[0]).u32(figures[1]).u16(figures[2]).u16(figures[3]).done()));

function at([e, n]: EN, time: number, accuracy = 8): Place {
  const [lon, lat] = fromNztm([e, n]);
  return { e: Math.round(e), n: Math.round(n), lon, lat, accuracy, height: null, speed: null, course: null, time };
}

/** A path that winds about, `metres` along. */
const path = (metres: number): EN => [1240000 + metres * 0.8 + 60 * Math.sin(metres / 90), 5030000 + metres * 0.5 + 60 * Math.cos(metres / 70)];
const metres = (line: EN[], breaks: number[]) => line.reduce((sum, p, i) => sum + (i && breaks.indexOf(i) < 0 ? distance(line[i - 1], p) : 0), 0);
const grid = (walks: Walks, id: number) => walks.line(id)!.fixes.map((f) => toNztm(f.at));
const spent = () => [...host.kept].filter(([key]) => key.startsWith('doc/walk')).reduce((sum, [, text]) => sum + text.length, 0);

test('a 10 hour walk fits, reads back true, and is not written over and over', () => {
  const walks = new Walks(new Store(0));
  told(walks, WALK.on, DAWN);
  for (let t = 0; t <= 36000; t += 3) walks.saw(at(path(t), DAWN + t), 500 + 300 * Math.sin(t / 5000));
  told(walks, WALK.ended, DAWN, [36000, 36000, 900, 800]);
  const { fixes, breaks } = walks.line(DAWN)!, line = grid(walks, DAWN);
  assert.deepEqual(breaks, []);
  assert.ok(fixes.length > 3500 && fixes.length < 7300, `${fixes.length} fixes`);
  const true_ = metres(Array.from({ length: 12001 }, (_, i) => path(i * 3)), []);
  assert.ok(Math.abs(metres(line, []) / true_ - 1) < 0.01);
  fixes.forEach((f, i) => assert.ok(distance(line[i], path(f.time! / 1000 - DAWN)) < 1.5));
  assert.equal(fixes[0].time, DAWN * 1000);
  assert.ok(spent() < 50000, `${spent()} characters`);
  assert.ok(host.writes < 800, `${host.writes} writes`);
  assert.deepEqual(walks.all().map((w) => [w.metres, w.seconds, w.climb, w.descent]), [[36000, 36000, 900, 800]]);
});

test('the script stops and starts, and only the time away is missing', () => {
  let walks = new Walks(new Store(0));
  told(walks, WALK.on, DAWN);
  for (let t = 0; t < 1800; t += 12) walks.saw(at(path(t), DAWN + t), 500);
  // Back in half a minute: one line, though what was not yet written is gone.
  walks = new Walks(new Store(0));
  for (let t = 1800; t < 1830; t += 12) walks.saw(at(path(t), DAWN + t), 500);
  told(walks, WALK.on, DAWN);
  for (let t = 1836; t < 3600; t += 12) walks.saw(at(path(t), DAWN + t), 500);
  assert.deepEqual(walks.line(DAWN)!.breaks, []);
  // Back in a quarter of an hour: a gap.
  walks = new Walks(new Store(0));
  told(walks, WALK.on, DAWN);
  for (let t = 4500; t < 5400; t += 12) walks.saw(at(path(t), DAWN + t), 500);
  const { fixes, breaks } = walks.line(DAWN)!;
  assert.equal(breaks.length, 1);
  assert.equal(fixes[breaks[0]].time, (DAWN + 4500) * 1000);
  assert.ok(DAWN + 3600 - fixes[breaks[0] - 1].time! / 1000 < 80);
  // And one that ended while the script was away.
  walks = new Walks(new Store(0));
  told(walks, WALK.ended, DAWN, [4500, 4500, 0, 0]);
  told(walks, WALK.ended, DAWN, [4500, 4500, 0, 0]);
  assert.equal(walks.all().length, 1);
  assert.deepEqual(walks.line(DAWN)!.breaks, breaks);
});

test('pauses, lost signal and a clock put right start new lines', () => {
  const walks = new Walks(new Store(0));
  let t = 0, clock = DAWN;
  const go = (seconds: number) => { for (const end = t + seconds; t < end; t += 12) walks.saw(at(path(t), clock + t), 400); };
  told(walks, WALK.on, DAWN);
  go(600);
  told(walks, WALK.paused, DAWN);
  go(600);
  told(walks, WALK.on, DAWN);
  go(600);
  t += 900;
  go(600);
  clock -= 3600;
  go(600);
  const { fixes, breaks } = walks.line(DAWN)!;
  assert.deepEqual(breaks.map((i) => Math.round(fixes[i].time! / 1000 - DAWN)), [1200, 2700, 3300 - 3600]);
  const file = readGpx(walks.gpx(DAWN)!);
  assert.deepEqual(file.lines[0].breaks, breaks);
});

test('poor fixes, jumps and the noise of a rest are left out', () => {
  const walks = new Walks(new Store(0));
  told(walks, WALK.on, DAWN);
  for (let t = 0; t < 600; t += 6) walks.saw(at(path(t), DAWN + t), 400);
  walks.saw(at([1300000, 5100000], DAWN + 600, 80), 400);
  walks.saw(at([1300000, 5100000], DAWN + 603, 8), 400);
  // An hour at rest, with 6 m of noise.
  for (let i = 0; i < 600; i++) walks.saw(at([path(600)[0] + 4 * Math.sin(i), path(600)[1] + 4 * Math.cos(i * 1.7)], DAWN + 606 + i * 6, 12), 400);
  const { breaks } = walks.line(DAWN)!, line = grid(walks, DAWN);
  assert.deepEqual(breaks, []);
  assert.ok(metres(line, []) < 720, `${metres(line, [])} m`);
  assert.ok(line.length < 180);
  // A ride: a new line where it ends, or where it is slow enough.
  for (let i = 1; i <= 100; i++) walks.saw(at([path(600)[0] + i * 200, path(600)[1]], DAWN + 4206 + i * 6), 400);
  assert.ok(walks.line(DAWN)!.breaks.length > 0);
});

test('when there is no more room walks lose detail, and only when none has any to spare does the oldest go', () => {
  const walks = new Walks(new Store(0));
  let day = 0;
  const record = (hours: number, end: boolean) => {
    const id = DAWN + day++ * 86400;
    told(walks, WALK.on, id);
    for (let t = 0; t < hours * 3600; t += 5) walks.saw(at(path(t * 1.2), id + t), 500 + 5 * Math.sin(t));
    if (end) told(walks, WALK.ended, id, [1, 1, 1, 1]);
    return id;
  };
  const points = (id: number) => walks.line(id)?.fixes.length ?? 0;
  const first = record(10, true), short = record(1, true), whole = [points(first), points(short)];
  assert.equal(walks.cost(), '');
  while (points(first) === whole[0]) record(14, true);
  assert.equal(walks.cost(), 'detail');
  for (let i = 0; i < 8; i++) record(14, true);
  assert.equal(walks.all().length, day);
  assert.equal(points(short), whole[1]);
  const { fixes, breaks } = walks.line(first)!, line = grid(walks, first);
  assert.ok(fixes.length > 600 && fixes.length < whole[0] / 1.9, `${fixes.length} of ${whole[0]} fixes`);
  assert.deepEqual([breaks, fixes[0].time], [[], first * 1000]);
  assert.ok(fixes[fixes.length - 1].time! / 1000 > first + 10 * 3600 - 60);
  fixes.forEach((f, i) => assert.ok(distance(line[i], path((f.time! / 1000 - first) * 1.2)) < 1.5));
  assert.ok(spent() < 260000, `${spent()} characters`);
  // Five days without an end: it is thinned as well, but only after all the others.
  const before = day, long = record(120, false);
  assert.equal(walks.all().length, before);
  assert.ok(points(long) > 5000 && points(first) > 600, `${points(long)} and ${points(first)} fixes`);
  assert.ok(spent() < 260000, `${spent()} characters`);
  const again = new Walks(new Store(0));
  told(again, WALK.on, long);
  assert.ok(again.line(long)!.fixes.length > 5000);
  told(walks, WALK.ended, long, [1, 1, 1, 1]);
  while (points(first)) record(14, true);
  assert.ok(walks.all().length > 30, `${walks.all().length} walks of 14 hours`);
  assert.equal(walks.cost(), 'oldest');
  assert.equal([...host.kept.keys()].filter((key) => key.startsWith('doc/walk/' + first)).length, 0);
});

test('names say where and when, and no two are the same', () => {
  const walks = new Walks(new Store(0));
  const out = (id: number, from: EN, to: EN) => {
    told(walks, WALK.on, id);
    for (let i = 0; i <= 200; i++) {
      const part = 1 - Math.abs(i - 100) / 100;
      walks.saw(at([from[0] + (to[0] - from[0]) * part, from[1] + (to[1] - from[1]) * part], id + i * 60), 700);
    }
    told(walks, WALK.ended, id);
    return walks.all().filter((w) => w.started === id)[0].name;
  };
  assert.equal(out(DAWN, [FLATS[0] + 4000, FLATS[1] - 3000], FLATS), 'Routeburn Flats Hut, Sun 27 Dec');
  assert.equal(out(DAWN + 7 * 3600, [FLATS[0] + 4000, FLATS[1] - 3000], FLATS), 'Routeburn Flats Hut, Sun 27 Dec, 14:00');
  assert.match(out(DAWN + 86400, [1160000, 5010000], [1160500, 5010500]), /^[A-Z]{2}\d\d \d{3} \d{3}, Mon 28 Dec$/);
  walks.rename(DAWN, '  Our  walk ');
  walks.rename(DAWN + 86400, ' ');
  assert.deepEqual(new Walks(new Store(0)).all().map((w) => w.name).slice(1), ['Routeburn Flats Hut, Sun 27 Dec, 14:00', 'Our walk']);
  assert.match(walks.gpx(DAWN)!, /<name>Our walk<\/name>/);
});

test('walks thrown away, removed, forgotten by the watch, or never seen', () => {
  const walks = new Walks(new Store(0));
  told(walks, WALK.on, DAWN);
  for (let t = 0; t < 600; t += 12) walks.saw(at(path(t), DAWN + t), 400 + t / 10);
  told(walks, WALK.discarded, DAWN);
  told(walks, WALK.discarded, DAWN);
  assert.equal(walks.line(DAWN), null);
  assert.equal(spent(), JSON.stringify({ now: null, walks: [] }).length);
  // The watch starts another without a word of the first: its figures come from its line.
  told(walks, WALK.on, DAWN);
  for (let t = 0; t < 600; t += 12) walks.saw(at(path(t), DAWN + t), 400 + t / 10);
  told(walks, WALK.on, DAWN + 1000);
  const [old] = walks.all();
  assert.equal(old.started, DAWN);
  assert.ok(old.metres > 500 && old.metres < 700 && old.climb > 50 && old.seconds > 550, JSON.stringify(old));
  // One that ended with the phone flat all day, while the next is being recorded.
  told(walks, WALK.ended, DAWN - 86400, [9000, 8000, 7, 6]);
  assert.deepEqual(walks.all().map((w) => w.metres), [old.metres, 9000]);
  assert.equal(walks.line(DAWN - 86400), null);
  walks.saw(at(path(0), DAWN + 1001), 1);
  assert.equal(walks.line(DAWN + 1000)!.fixes.length, 1);
  walks.remove(DAWN + 1000);
  walks.remove(DAWN);
  assert.deepEqual(walks.all().map((w) => w.started), [DAWN - 86400]);
  assert.equal(walks.line(DAWN), null);
});

test('a walk begins where we were when it was started', () => {
  mock.timers.enable({ apis: ['Date'], now: DAWN * 1000 });
  const walks = new Walks(new Store(0));
  walks.saw(at(path(0), DAWN - 20), 400);
  told(walks, WALK.on, DAWN);
  walks.saw(at(path(20), DAWN + 12), 400);
  mock.timers.reset();
  assert.deepEqual(walks.line(DAWN)!.breaks, []);
  assert.equal(walks.line(DAWN)!.fixes[0].time, (DAWN - 20) * 1000);
});

test('a full phone keeps the walks it has, and takes the line when it can', () => {
  const walks = new Walks(new Store(0));
  told(walks, WALK.on, DAWN);
  told(walks, WALK.ended, DAWN, [1, 1, 1, 1]);
  told(walks, WALK.on, DAWN + 100);
  const real = localStorage.setItem;
  localStorage.setItem = () => { throw new Error('QuotaExceededError'); };
  for (let t = 0; t < 7200; t += 5) walks.saw(at(path(t), DAWN + 100 + t), 400);
  localStorage.setItem = real;
  for (let t = 7200; t < 7300; t += 5) walks.saw(at(path(t), DAWN + 100 + t), 400);
  told(walks, WALK.ended, DAWN + 100, [7000, 7200, 1, 1]);
  const again = new Walks(new Store(0));
  assert.equal(again.all().length, 2);
  const { fixes, breaks } = again.line(DAWN + 100)!;
  assert.ok(fixes.length > 700, `${fixes.length} fixes`);
  assert.equal(fixes[0].time, (DAWN + 100) * 1000);
  assert.deepEqual(breaks, []);
});
