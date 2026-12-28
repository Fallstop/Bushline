import { asked, forget, kept, serve } from './host.ts';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { beforeEach, mock, test } from 'node:test';
import { fromBase64, Reader, utf8, Writer } from '../common/phone/bytes.ts';
import { Files } from '../common/phone/files.ts';
import { fromNztm, type EN } from '../common/phone/geo.ts';
import { writeGpx, type Fix } from '../common/phone/gpx.ts';
import { KIND, PLACE, ROUTE, SORRY, TELL } from '../common/phone/messages.ts';
import type { Radio } from '../common/phone/radio.ts';
import { decode, encode, FINISH, MARK, WAYPOINT } from '../common/phone/route.ts';
import { Store } from '../common/phone/store.ts';
import { Routes } from '../app/phone/routes.ts';
import type { RecordedWalk } from '../app/phone/fixes.ts';
import type { Walks } from '../app/phone/walks.ts';
import places from '../app/phone/places.json' with { type: 'json' };

(globalThis as any).ORIGIN = '';
const golden = JSON.parse(readFileSync(new URL('golden/network.json', import.meta.url), 'utf8'));
const guide = places.walks.find((row) => row[3] === 'Otira Valley Track')! as any[];
const stop = (along: number, id: number) => ({ along, kind: KIND.hut, id, name: 'Hut' });
const afar = places.stays[0][0] as number;  // a hut that is nowhere near this line
const guideRoute = {
  name: 'Otira', metres: guide[10], climb: 0, descent: 0, minutes: 45, loop: false, points: [[0, 0], [100, 400], [guide[10], 0]] as EN[],
  heights: Array.from({ length: 128 }, (_, i) => 700 + i), stops: [stop(5, 8), stop(10, 7), stop(20, afar), stop(30, 0)], marks: [],
};
const guideBlob = encode(guideRoute);
guide[9] = guideBlob.length;
const flags = (id: number) => [0, 0, 0, 0, 0, 0, 0, PLACE.closed | PLACE.alert, PLACE.alert, 0][id] ?? 0;

let signal = true;
const recordings = new Map<number, { fixes: Fix[]; breaks: number[] }>();
const all: RecordedWalk[] = [];
const sent: { type: number; body: Reader }[] = [];

function start() {
  const store = new Store(1e6);
  const radio = { send: async (type: number, body: Uint8Array) => { sent.push({ type, body: new Reader(body) }); return true; } } as unknown as Radio;
  const walks = { all: () => all, line: (id: number) => recordings.get(id) ?? null } as unknown as Walks;
  return new Routes(radio, new Files(store, () => {}), store, walks, flags);
}

beforeEach(() => {
  forget();
  recordings.clear();
  all.length = sent.length = 0;
  signal = true;
  serve((url, headers) => {
    if (!signal) return null;
    if (url === '/topo/watch.json') return { status: 200, body: JSON.stringify({ map: { url: '/m', headBytes: 1 }, heights: { url: '/h', headBytes: 1 } }) };
    if (url === '/topo/network.json') return { status: 200, body: '{"url":"/n"}' };
    if (url === '/topo/' + places.walksFile) return { status: 206, body: guideBlob };
    const body = url === '/n' && golden.reads[headers.Range.slice(6)];
    return body ? { status: 206, body: fromBase64(body) } : null;
  });
});

const request = (from: number, id: number, walker: EN = [0, 0], to: EN = [0, 0], name = '') =>
  new Reader(new Writer().u8(from).u32(id).i32(Math.round(walker[0])).i32(Math.round(walker[1])).i32(Math.round(to[0])).i32(Math.round(to[1])).str8(name).done());

async function ask(routes: Routes, ...args: Parameters<typeof request>) {
  await routes.ask(request(...args));
  assert.equal(sent.length, 1);
  const { type, body } = sent.pop()!;
  if (type === TELL.sorry) { assert.equal(body.u8(), 6); return body.u8(); }
  assert.deepEqual([type, body.u8(), body.u32()], [TELL.route, args[0], args[1]]);
  return body.take(body.left);
}

const line = (points: EN[], name = 'Ridge', more = '') => writeGpx(name, points.map((p) => ({ at: fromNztm(p), height: null, time: null }))).replace('<trk>', more + '<trk>');
const waypoint = (p: EN, name: string) => { const [lon, lat] = fromNztm(p); return `<wpt lat="${lat}" lon="${lon}"><name>${name}</name></wpt>`; };
const along = (metres: number, step = 50, from: EN = [1500000, 5300000]): EN[] =>
  Array.from({ length: metres / step + 1 }, (_, i): EN => [from[0] + i * step, from[1]]);

test('a walk of the guide is sent with DOC\'s time if that is longer, and what is closed, has an alert or lies off the line', async () => {
  const routes = start(), told = encode({ ...guideRoute, minutes: 60, stops: guideRoute.stops.map((s, i) => ({ ...s, kind: s.kind | [0x40, 0xc0, 0x20, 0][i] })) });
  assert.deepEqual([guide[4], guide[5]], ['1 hr one way', '1.7 km one way']);
  assert.deepEqual(await ask(routes, ROUTE.walk, guide[0]), told);
  assert.deepEqual(await ask(routes, ROUTE.walk, guide[0]), told);
  assert.equal(await ask(routes, ROUTE.walk, 1), SORRY.gone);
  signal = false;
  kept.clear();
  assert.equal(await ask(start(), ROUTE.walk, guide[0]), SORRY.noNetwork);
});

test('over the tracks: the huts passed, a finish by its name, and no heights without them', async () => {
  const routes = start(), [flats, mueller, closed, nowhere] = golden.walks;
  const back = decode(await ask(routes, ROUTE.tracks, 5, flats.from, flats.to, 'Lake Mackenzie Hut') as Uint8Array);
  assert.equal(back.name, 'Lake Mackenzie Hut');
  assert.ok(Math.abs(back.metres / 1000 - flats.km) < 0.01);
  assert.deepEqual(back.stops.map((stop) => stop.name), ['Routeburn Flats Hut', 'Routeburn Falls Hut', 'Harris Shelter', 'Lake Mackenzie Hut']);
  // The way goes by the door of each.
  assert.deepEqual(back.stops.map((stop) => stop.kind & 0x20), [0, 0, 0, 0]);
  assert.deepEqual([back.heights, back.climb, back.minutes], [[], 0, Math.round(back.metres / 4000 * 60)]);

  const shut = decode(await ask(routes, ROUTE.tracks, 5, closed.from, closed.to, 'My camp') as Uint8Array);
  assert.ok(shut.marks.some((mark) => mark.kind === MARK.closed && mark.to - mark.from > 2000));
  assert.deepEqual(shut.stops[shut.stops.length - 1].name, 'My camp');
  assert.ok(decode(await ask(routes, ROUTE.tracks, 5, mueller.from, mueller.to) as Uint8Array).stops.length > 1);

  assert.equal(await ask(routes, ROUTE.tracks, 5, nowhere.from, nowhere.to, 'x'), SORRY.noWay);
  const before = asked.length;
  assert.equal(await ask(routes, ROUTE.tracks, 5, flats.from, [flats.from[0] + 41000, flats.from[1]], 'x'), SORRY.far);
  assert.equal(await ask(routes, ROUTE.tracks, 5, flats.from, flats.from, 'x'), SORRY.there);
  assert.equal(asked.length, before);
  signal = false;
  kept.clear();
  assert.equal(await ask(start(), ROUTE.tracks, 5, flats.from, flats.to, 'x'), SORRY.noNetwork);
});

test('only the last thing asked for is answered', async () => {
  const routes = start(), { from, to } = golden.walks[0];
  await Promise.all([routes.ask(request(ROUTE.tracks, 1, from, to, 'x')), routes.ask(request(ROUTE.walk, guide[0]))]);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].body.u8(), ROUTE.walk);
});

test('the way back is as long as what was walked, zigzags and all', async () => {
  const legs = Array.from({ length: 40 }, (_, i): [number, number] => [1220000 + (i % 2) * 200, 5036000 + i * 30]);
  const fixes = legs.slice(1).flatMap(([e, n], i) => Array.from({ length: 20 }, (_, k): Fix => ({ at: fromNztm([legs[i][0] + (e - legs[i][0]) * k / 20, legs[i][1] + (n - legs[i][1]) * k / 20]), height: i, time: (i * 20 + k) * 10000 })));
  recordings.set(66, { fixes, breaks: [] });
  signal = false;
  const back = decode(await ask(start(), ROUTE.back, 66) as Uint8Array), walked = 39 * Math.hypot(200, 30);
  assert.ok(Math.abs(back.metres / walked - 1) < 0.03, `${back.metres} of ${walked}`);
});

test('the way back is the walk so far turned round, without the rests', async () => {
  const fixes = along(2000, 10).flatMap((p, i) => Array.from({ length: i === 100 ? 200 : 1 }, (_, k): Fix =>
    ({ at: fromNztm([p[0] + k % 7, p[1] + k % 5]), height: 100 + i, time: i * 1000 })));
  recordings.set(77, { fixes, breaks: [] });
  all.push({ started: 88, name: 'Walk, Tue 10 Nov', metres: 2100, seconds: 7500, climb: 200, descent: 0 });
  recordings.set(88, { fixes, breaks: [] });
  signal = false;
  const routes = start(), back = decode(await ask(routes, ROUTE.back, 77) as Uint8Array);
  assert.ok(Math.abs(back.metres - 2000) < 20, String(back.metres));
  assert.ok(back.points[0][0] > back.points[back.points.length - 1][0]);
  assert.ok(back.heights[0] > back.heights[127] && Math.abs(back.descent - 200) < 10, String(back.descent));
  assert.deepEqual(back.stops.map((stop) => stop.name), ['Finish']);
  const again = decode(await ask(routes, ROUTE.recorded, 88) as Uint8Array);
  assert.deepEqual([again.name, again.metres, again.stops[0].along], ['Walk, Tue 10 Nov', 2100, 2100]);
  assert.equal(await ask(routes, ROUTE.back, 99), SORRY.gone);
  assert.deepEqual(routes.rows().map((row) => [row.id, row.kind, row.name, row.note]), [[88, KIND.recorded, 'Walk', 'Tue 10 Nov, 2.10 km, 2 h 5 min']]);
  all[0].name = 'Routeburn Falls Hut, Mon 9 Nov, 16:05';
  assert.deepEqual([routes.rows()[0].name, routes.rows()[0].note], ['Routeburn Falls Hut', 'Mon 9 Nov, 16:05, 2.10 km']);
  // Too long for a route, whose name ends with a whole word then.
  all[0].name = 'Upper Travers Valley and Blue Lake Hut, Mon 9 Nov';
  assert.equal(decode(await ask(routes, ROUTE.recorded, 88) as Uint8Array).name, 'Upper Travers Valley and Blue Lake Hut');
});

test('the way back is reckoned at the pace of the way here, less its rests and gaps', async () => {
  // Up 300 m in 3 km, a fix every 10 m, with an hour's rest halfway, and 2 km in a car that were not recorded.
  const climb = (every: number): { fixes: Fix[]; breaks: number[] } => {
    let time = 0;
    const fixes = along(3000, 10).flatMap((p, i) => Array.from({ length: i === 150 ? 61 : 1 }, (_, k): Fix =>
      ({ at: fromNztm([p[0] + (i > 200 ? 2000 : 0), p[1]]), height: 100 + i, time: (time += k ? 60 : i === 201 ? 600 : every) * 1000 })));
    return { fixes, breaks: [261] };
  };
  signal = false;
  const usual = 60 * (5 / 4 + 300 / 500 / 2), here = (5 / 4 + 300 / 300 / 2) * 3 / 5;
  for (const [every, times] of [[1, 1], [3, 0.6], [18, 1.5 / here], [36, 3 / here]] as [number, number][]) {
    recordings.set(77, climb(every));
    const back = decode(await ask(start(), ROUTE.back, 77) as Uint8Array);
    assert.ok(Math.abs(back.metres - 5000) < 20 && Math.abs(back.descent - 300) < 10, `${back.metres} m, ${back.descent} down`);
    assert.ok(Math.abs(back.minutes / usual - times) < 0.03 * times, `${every} s: ${back.minutes} min, not ${usual * times}`);
  }
});

test('a GPX file becomes routes, with its places for stops and its gaps marked', async () => {
  signal = false;
  const routes = start(), points = along(6000);
  const spots = [waypoint([1502000, 5300040], 'Ford'), waypoint([1503000, 5301000], 'Far off'), waypoint([1506010, 5300000], 'Road end')].join('');
  const file = line(points, 'Ridge', spots).replace('</gpx>', /<trk>.*<\/trk>/s.exec(line(along(3000), 'Ridge'))![0] + '</gpx>');
  const added = await routes.add(file);
  assert.deepEqual(added.map((route) => [route.name, route.metres]), [['Ridge', 6000], ['Ridge 2', 3000]]);
  assert.deepEqual(routes.own(), added);
  const back = decode(await ask(routes, ROUTE.yours, added[0].id) as Uint8Array);
  assert.deepEqual(back.stops.map(({ along, kind, name }) => [along, kind, name]), [[2000, WAYPOINT, 'Ford'], [6000, FINISH, 'Road end']]);

  const split = writeGpx('Split', points.filter((_, i) => i < 40 || i > 50).map((p) => ({ at: fromNztm(p), height: 5, time: null })), [40]);
  const [gap] = await routes.add(split);
  assert.deepEqual(decode(await ask(routes, ROUTE.yours, gap.id) as Uint8Array).marks, [{ from: 1950, to: 2550, kind: MARK.noTrack }]);

  assert.equal((await routes.add(split)).length, 1);
  assert.equal(routes.own().length, 3);
  routes.rename(gap.id, 'Ōtaki – high route');
  assert.equal(routes.rows()[0].name, 'Ōtaki - high route');
  assert.equal(decode(await ask(routes, ROUTE.yours, gap.id) as Uint8Array).name, 'Ōtaki - high route');
  routes.rename(gap.id, 'Ōtaki Forks to Kime Hut by the high route');
  assert.equal(decode(await ask(routes, ROUTE.yours, gap.id) as Uint8Array).name, 'Ōtaki Forks to Kime Hut by the high');
  assert.equal(routes.rows()[0].name, 'Ōtaki Forks to Kime Hut by the high route');
  routes.remove(gap.id);
  assert.equal(await ask(routes, ROUTE.yours, gap.id), SORRY.gone);
  assert.deepEqual(start().own(), added);
});

test('a file of many tracks waits no longer for the heights than one', async () => {
  mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  try {
    const none = { heights: () => new Promise(() => {}) } as unknown as Files, store = new Store(1e6);
    const routes = new Routes({} as Radio, none, store, { all: () => all } as unknown as Walks, flags);
    const track = (name: string) => /<trk>.*<\/trk>/s.exec(line(along(3000), name))![0];
    let added = 0, seconds = 0;
    routes.add(`<gpx>${['A', 'B', 'C', 'D'].map(track).join('')}</gpx>`).then((all) => { added = all.length; });
    for (; !added && seconds < 100; seconds++) {
      await new Promise(setImmediate);
      mock.timers.tick(1000);
    }
    assert.equal(added, 4);
    assert.ok(seconds < 22, String(seconds));
  } finally { mock.timers.reset(); }
});

test('a loop comes back to its start, and too many places are thinned to an even spread', async () => {
  signal = false;
  const routes = start(), ring = along(3000).concat(along(3000).reverse().map(([e, n]): EN => [e, n + 400]));
  ring.push([1500000, 5300020]);
  const [loop] = await routes.add(line(ring));
  const back = decode(await ask(routes, ROUTE.yours, loop.id) as Uint8Array);
  assert.ok(back.loop);
  assert.deepEqual(back.points[0], back.points[back.points.length - 1]);

  const crowd = Array.from({ length: 60 }, (_, i) => waypoint([1500100 + i * 95, 5300000], 'P' + i)).join('');
  const [long] = await routes.add(line(along(6000), 'Crowd', crowd));
  const { stops } = decode(await ask(routes, ROUTE.yours, long.id) as Uint8Array);
  assert.equal(stops.length, 24);
  assert.ok(stops.every((stop, i) => !i || stop.along - stops[i - 1].along < 700), stops.map((stop) => stop.along).join());
});

test('what cannot be followed says why, and leaves nothing behind', async () => {
  signal = false;
  const routes = start();
  await assert.rejects(routes.add('<gpx></gpx>'), /no track/);
  await assert.rejects(routes.add(`<gpx>${waypoint([1500000, 5300000], 'A')}</gpx>`), /no route to follow/);
  await assert.rejects(routes.add('<gpx><trk><trkseg><trkpt lat="51" lon="0"/><trkpt lat="51.1" lon="0"/></trkseg></trk></gpx>'), /not in New Zealand/);
  await assert.rejects(routes.add(line([[1500000, 5300000], [1500003, 5300000]])), /go nowhere/);
  const jagged = (n: number) => Array.from({ length: 700 }, (_, i): EN => [1500000 + i * 60, 5300000 + (i * 7919 + n) % 300]);
  await assert.rejects((async () => { for (let n = 0; n < 60; n++) await routes.add(line(jagged(n), 'N' + n)); })(), /no room/);
  const stored = [...kept.keys()].filter((key) => key.startsWith('doc/route/'));
  assert.equal(stored.length, routes.own().length);
  assert.ok([...kept].reduce((sum, [key, text]) => sum + (/route/.test(key) ? text.length : 0), 0) < 120000);
  assert.ok(utf8(kept.get('doc/routes')!).length < 10000);

  // Those that Bushline has make room, the oldest first, and no more of them than it takes.
  const [oldest, second, third] = routes.own().reverse(), count = routes.own().length;
  for (const { id } of [second, third]) routes.give(id);
  assert.deepEqual(routes.rows(true).map((row) => row.id), routes.own().filter((route) => !route.given).map((route) => route.id));
  assert.equal(routes.rows(true).length, count - 2);
  const [added] = await routes.add(line(jagged(100), 'Late'));
  assert.deepEqual(routes.own().map((route) => route.id).filter((id) => [added.id, oldest.id, second.id, third.id].includes(id)), [added.id, third.id, oldest.id]);
  assert.equal(await ask(routes, ROUTE.yours, second.id), SORRY.gone);
  assert.ok(routes.bytes(third.id));
  await routes.add(line(jagged(101), 'Later'));
  await assert.rejects(routes.add(line(jagged(102), 'Last')), /no room/);
  assert.equal([...kept.keys()].filter((key) => key.startsWith('doc/route/')).length, routes.own().length);
  assert.ok(routes.bytes(oldest.id));
});
