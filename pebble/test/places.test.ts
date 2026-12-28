import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { asked, forget, serve } from './host.ts';
import type { Radio } from '../common/phone/radio.ts';
import type { Routes } from '../app/phone/routes.ts';
import type { Row } from '../app/phone/row.ts';
import { Reader, Writer } from '../common/phone/bytes.ts';
import { ASK, KIND, LIST, PLACE, SORRY, TELL } from '../common/phone/messages.ts';
import { Store } from '../common/phone/store.ts';
import { facilities } from '../app/phone/facilities.ts';
import { sift } from '../app/phone/notices.ts';
import { brief, figures, hard, hours, inFull, isPiece, shape, signMinutes, times } from '../app/phone/walkWords.ts';

(globalThis as any).ORIGIN = '';
const { Places } = await import('../app/phone/places.ts');
const data = (await import('../app/phone/places.json', { with: { type: 'json' } })).default as any;
const { placeId } = await import('../common/phone/alerts.ts');

const DAY = 86400000, NOW = Date.UTC(2026, 11, 27, 9);
const mueller = data.stays.find((s: any) => s[5] === 'Mueller Hut'), hooker = data.walks.find((w: any) => w[3] === 'Hooker Valley Track');
let now = NOW, sent: { type: number; body: Reader; bytes: Uint8Array }[] = [];
const own: Row[] = [{ id: 7, kind: KIND.route, flags: PLACE.line, e: 1700000, n: 5400000, height: null, name: 'My loop', note: '7.4 km' }];
const open = (most = 4200) => {
  sent = [];
  const radio = { most, send: async (type: number, bytes: Uint8Array) => { sent.push({ type, bytes, body: new Reader(bytes) }); return true; } };
  return new Places(radio as unknown as Radio, new Store(0), { rows: (rest = false) => rest ? [] : own } as unknown as Routes, () => now);
};
const list = (what: number, e: number, n: number, words = '') => new Reader(new Writer().u8(what).i32(e).i32(n).str8(words).done());
const card = (id: number) => new Reader(new Writer().u32(id).done());
const row = (r: Reader): Row => ({ id: r.u32(), kind: r.u8(), flags: r.u8(), e: r.i32(), n: r.i32(), height: r.i16(), name: r.str8(), note: r.str8() });
const rows = (r: Reader) => { const all: Row[] = []; r.u8(); while (r.left) all.push(row(r)); return all; };
const times8 = <T>(r: Reader, read: () => T): T[] => Array.from({ length: r.u8() }, read);
function readCard(r: Reader) {
  const place = row(r), shown = times8(r, () => [r.str8(), r.str8()]), count = r.u8(), grave = r.u8(), notes = r.u8();
  const alerts = Array.from({ length: count }, () => ({ heading: r.str8(), text: r.text(r.u16()) }));
  const facts = times8(r, () => r.str8());
  assert.equal(r.left, 0);
  return { place, shown, grave, notes, alerts, facts };
}

const live = (alerts: { [id: string]: [string, string][] }, checkedAt = '2026-12-27T08:00:00Z') => ({ status: 200, headers: { etag: '"1"' }, body: JSON.stringify({
  schemaVersion: 1, dataset: 'doc-guide', checkedAt,
  features: Object.keys(alerts).map((id) => ({ id, properties: { alerts: alerts[id].map(([heading, text]) => ({ heading, date: '1 December 2026', blocks: [['p', text]] })) } })),
}) });

beforeEach(() => { forget(); now = NOW; serve(() => null); });

test('huts near a place, the nearest first, answered with no signal', async () => {
  await open().list(list(LIST.stays, mueller[2] + 40, mueller[3]));
  assert.equal(sent.length, 1);
  assert.equal(sent[0].type, TELL.list);
  const found = rows(sent[0].body), far = found.map((p) => Math.hypot(p.e - mueller[2] - 40, p.n - mueller[3]));
  assert.equal(found.length, 24);
  assert.deepEqual([found[0].name, found[0].note, found[0].flags, found[0].height], ['Mueller Hut', '28 bunks', PLACE.bookable, mueller[4]]);
  assert.deepEqual(far, [...far].sort((a, b) => a - b));
});

test('walks say their time and distance, and whether there is a line', async () => {
  await open().list(list(LIST.walks, hooker[1], hooker[2]));
  const [first] = rows(sent[0].body);
  assert.deepEqual([first.id, first.kind, first.note, first.flags], [hooker[0], KIND.walk, times(hours(hooker[4]), hooker[5]), hooker[9] ? PLACE.line : 0]);
});

test('a walk is as near as the nearer of its ends, and says which that is', async () => {
  const [id, e, n] = hooker, through = data.walks.find((w: any) => w[9] && Math.hypot(w[13] - w[1], w[14] - w[2]) > 30000 && w[13]);
  const at = async (x: number, y: number) => { const places = open(); await places.list(list(LIST.walks, x, y)); return rows(sent[0].body); };
  const near = (await at(through[13], through[14])).filter((r) => r.id === through[0])[0];
  assert.deepEqual([near.e, near.n, near.flags & PLACE.end], [through[13], through[14], PLACE.end]);
  const start = (await at(through[1], through[2])).filter((r) => r.id === through[0])[0];
  assert.deepEqual([start.e, start.n, start.flags & PLACE.end], [through[1], through[2], 0]);
  assert.equal((await at(e, n)).filter((r) => r.id === id)[0].flags & PLACE.end, 0);
  // With no position neither end is nearer.
  assert.deepEqual((await at(0, 0)).filter((r) => r.flags & PLACE.end), []);
});

test('a list never outgrows what the watch takes', async () => {
  await open(300).list(list(LIST.stays, 1800000, 5480000));
  assert.ok(sent[0].bytes.length <= 300 && rows(sent[0].body).length > 3);
});

test('your routes, and a search of them with the guide', async () => {
  const places = open();
  await places.list(list(LIST.yours, 0, 0));
  assert.deepEqual(rows(sent[0].body).map((r) => r.name), ['My loop']);
  // Beside Bushline's list, of what that has not got.
  await places.list(list(LIST.yours, 1, 0));
  assert.deepEqual([...sent.pop()!.bytes], [LIST.yours]);
  await places.list(list(LIST.search, 1700000, 5400000, 'my loop'));
  assert.equal(rows(sent[1].body)[0].name, 'My loop');
  await places.list(list(LIST.search, 1700000, 5400000, 'miller hut'));
  assert.equal(rows(sent[2].body)[0].name, 'Mueller Hut');
  own[0].name = 'Windy ridge';
  await places.list(list(LIST.search, 1700000, 5400000, 'windy ridge'));
  own[0].name = 'My loop';
  assert.equal(rows(sent[3].body)[0]?.name, 'Windy ridge');
});

test('a card says what the guide has, and that alerts were not checked', async () => {
  const places = open();
  await places.card(card(mueller[0]));
  const said = readCard(sent[0].body);
  assert.equal(said.place.note, 'Serviced alpine hut');
  assert.deepEqual(said.shown, [['bunks', '28'], ['height', '1,810 m']]);
  assert.deepEqual(said.alerts, [{ heading: 'Alerts not checked yet', text: '' }]);
  assert.equal(said.grave, 0);
  assert.equal(said.facts.length, 1);
  await places.card(card(12345));
  assert.deepEqual([sent[1].type, ...sent[1].bytes], [TELL.sorry, ASK.card, SORRY.gone]);
});

test('news of alerts is sent again, unless something else was asked for since', async () => {
  const id = 'doc:AORANGFP-HS01-HT01';  // Tauanui Hut
  const news = () => live({ [id]: [['Car park fees at Tauanui', 'Pay.'], ['Predator control', 'Bait.'], ['Tauanui Hut closed', 'Flood.']] });
  serve(news);
  const places = open();
  await places.card(card(placeId(id)));
  const [first, second] = sent.map((s) => readCard(s.body));
  assert.deepEqual([first.place.flags, first.alerts.length], [0, 1]);
  assert.deepEqual([second.place.flags, second.grave], [PLACE.closed | PLACE.alert, 1]);
  assert.deepEqual(second.alerts, [{ heading: 'Tauanui Hut closed', text: 'Flood.\n\nSince 1 Dec 2026.' }, { heading: 'Predator control', text: 'Bait.\n\nSince 1 Dec 2026.' }]);
  assert.equal(sent.length, 2);
  assert.equal(asked.length, 1);

  const again = open();
  now += DAY;
  serve(() => live({}));
  const waiting = again.card(card(placeId(id)));
  await again.card(card(mueller[0]));
  await waiting;
  assert.deepEqual(sent.map((s) => readCard(s.body).place.name), ['Tauanui Hut', 'Mueller Hut']);
});

test('what DOC says of rivers and tides comes after what closes a walk and before other alerts, and is no alert', async () => {
  const id = 'doc-walk:548b954223d34969abd41927614345d9', wet = data.walks.find((w: any) => w[0] === placeId(id));
  serve(() => live({ [id]: [['Predator control', 'Bait.'], ['Track closed', 'Slip.']] }));
  await open().card(card(wet[0]));
  const [first, second] = sent.map((s) => readCard(s.body));
  assert.deepEqual([first.grave, first.notes, first.place.flags & PLACE.alert, first.alerts.length], [0, 2, 0, 3]);
  assert.deepEqual(first.alerts.slice(0, 2), [{ heading: 'Rivers', text: wet[11] }, { heading: 'Tides', text: wet[12] }]);
  assert.ok(/impassable/.test(wet[11]) && /tide/.test(wet[12]));
  assert.deepEqual([second.grave, second.notes, second.alerts.map((a) => a.heading)], [1, 2, ['Track closed', 'Rivers', 'Tides', 'Predator control']]);
});

test('a stop of a route is told of as the lists tell of it, however old the alerts', async () => {
  const id = 'doc:AORANGFP-HS01-HT01', shut = data.stays.find((s: any) => s[8] & 2);
  serve(() => live({ [id]: [['Tauanui Hut closed', 'Flood.']] }));
  const places = open();
  assert.equal(places.flags(placeId(id)), 0);
  await places.card(card(mueller[0]));
  assert.deepEqual([placeId(id), mueller[0], shut[0], 0].map((stop) => places.flags(stop)), [PLACE.closed | PLACE.alert, 0, PLACE.closed, 0]);
  now += DAY;
  assert.equal(places.flags(placeId(id)), PLACE.closed | PLACE.alert);
});

test('long alerts are cut to what the watch takes', async () => {
  const id = 'doc:AORANGFP-HS01-HT01', long = 'Kēkerengū is a word. '.repeat(200);
  serve(() => live({ [id]: [['One', long], ['Two', long]] }));
  await open(2000).card(card(placeId(id)));
  assert.ok(sent[1].bytes.length <= 2000);
  const { alerts } = readCard(sent[1].body);
  assert.ok(alerts[0].text.length > 800 && alerts[0].text.slice(-4) === ' ...' && !/\ufffd/.test(alerts[0].text));
});

test('old alerts say how old', async () => {
  serve(() => live({}));
  const places = open();
  await places.card(card(mueller[0]));
  serve(() => null);
  now += 3 * DAY;
  await places.card(card(mueller[0]));
  assert.deepEqual(readCard(sent[sent.length - 1].body).alerts, [{ heading: 'Alerts checked 3 days ago', text: '' }]);
});

const alert = (heading: string, text = '') => ({ heading, text, since: '' });
test('what closes a place comes first, and only its own closing closes it', () => {
  const said = sift('Tauanui Hut', [alert('Predator control'), alert('Car park fees at Tauanui'), alert('Track to Tauanui Hut closed'), alert('Tauanui Hut closed', 'Flood')]);
  assert.deepEqual([said.closed, said.grave, said.alerts.map((a) => a.heading)], [true, 2, ['Tauanui Hut closed', 'Track to Tauanui Hut closed', 'Predator control']]);
  const shut: [string, string][] = [['Ōkura Bush Track', 'Okura Bush Track is temporarily closed'], ['Jam Hut', 'Jam Hut temporary closure'], ['The Chasm Walk', 'Chasm Walk closed for construction'],
    ['Tatare Tunnels Walk', 'Tatare Tunnel Walk closed'], ['Cameron Lookout Walk', 'Cameron Lookout closed due to a slip'], ['Square Kauri Tree', 'Square Kauri Tree Track closed']];
  for (const [name, heading] of shut) assert.ok(sift(name, [alert(heading)]).closed, heading);
  const open: [string, string][] = [
    ['Kelly Knight Hut', 'Kelly Knight Hut Track closed'], ['Cameron Hut', 'Track towards Cameron Hut closed'], ['Washpool Hut', 'Access from Cape Palliser Road to Washpool Hut closed'],
    ['Hope Arm Hut', 'Hope Arm Hut closed for repairs 15 to 18 January 2027'], ['Bain Bay Walk', 'Bain Bay Walk partially closed'], ['Ōkura Bush Walkway', 'Okura Bush Walkway closure'],
  ];
  for (const [name, heading] of open) assert.deepEqual([sift(name, [alert(heading)]).closed, sift(name, [alert(heading)]).grave], [false, 1], heading);
  for (const heading of ['Abel Tasman Coast Track fire pits closed', 'Jervois Hut fireplace closed', 'Reroute completed between Shovel Flat and Pearl Flat'])
    assert.equal(sift('Jervois Hut', [alert(heading)]).grave, 0, heading);
});

test('a walk in DOC\'s words', () => {
  assert.deepEqual([shape('4-6 hr return', '13.4 km return'), figures('4-6 hr return', '13.4 km return'), times('4-6 hr return', '13.4 km return')],
    ['Return walk', [['time', '4-6 hr'], ['distance', '13.4 km']], '4-6 hr, 13.4 km return']);
  // Which of the two is there and back must stay clear.
  assert.deepEqual([shape('1 hr 20 min', '3.6 km return'), figures('1 hr 20 min', '3.6 km return')], ['Walk', [['time', '1 hr 20 min'], ['distance', '3.6 km return']]]);
  assert.deepEqual([shape('45 min', '2 km loop'), times('45 min', '2 km loop')], ['Loop walk', '45 min, 2 km loop']);
  assert.deepEqual([shape('', ''), figures('', ''), times('', '')], ['Walk', [], '']);
  assert.equal(times('3 hr to lookout', ''), '3 hr to lookout');
  assert.deepEqual(['Easy', 'Intermediate', 'Advanced', 'Expert', 'Easy, Advanced', ''].map(hard), ['', '', ', hard', ', very hard', ', hard in parts', '']);
});

test('a text that a card would cut is there in full as well', () => {
  assert.equal(brief('8-11 hr (Routeburn carpark - Lake Sylvan)'), '8-11 hr');
  assert.deepEqual(inFull('8-11 hr (Routeburn carpark - Lake Sylvan)', '20 km return'), ['Time: 8-11 hr (Routeburn carpark - Lake Sylvan)']);
  assert.deepEqual(inFull('4 hr to bush edge, 6-8 hr to rock bivvy', ''), ['Time: 4 hr to bush edge, 6-8 hr to rock bivvy']);
  assert.deepEqual(inFull('8 hr (return), 3-4 hrs one way', ''), ['Time: 8 hr (return), 3-4 hrs one way']);
  assert.deepEqual(inFull('2 hr 30 min - 3 hr one way', '10 km (one way)'), []);
});

test('DOC\'s time for a line, where it is one figure and of that line', () => {
  assert.equal(signMinutes('1 hr one way', '3 km one way', 3100, false), 60);
  assert.equal(signMinutes('7 hr return', '21 km return', 10400, false), 210);
  assert.equal(signMinutes('1 hr 30 min loop', '4 km loop', 4000, true), 90);
  assert.equal(signMinutes('45 min return', '3 km return', 3000, true), 45);
  assert.equal(signMinutes('5 hr', '8 km one way', 7949, false), 300);
  assert.equal(signMinutes('3 hr', '6 km return', 3243, false), 90);
  assert.equal(signMinutes('5-6 hr one way', '12 km one way', 12072, false), 300);
  // Days, no telling whether it is there and back, another line, or no distance to tell that by.
  for (const [time, far] of [['2-4 days one way', '32 km one way'], ['1 hr', '3 km'], ['1 hr one way', '4 km one way'], ['1 hr one way', '']])
    assert.equal(signMinutes(time, far, 3000, false), 0, time);
});

test('hours are written one way, and a line that is only a piece of a walk is known', () => {
  assert.deepEqual(['4-6 hrs one way', '1 hour', '1hr 30 min', '3 h'].map(hours), ['4-6 h one way', '1 h', '1 h 30 min', '3 h']);
  assert.deepEqual([isPiece('', '84 km one way', 3000, 0), isPiece('', '84 km one way', 43000, 0), isPiece('', '8 km return', 1900, 0), isPiece('', '8 km return', 4000, 0), isPiece('', '', 10, 0)], [true, false, true, false, false]);
  assert.deepEqual([isPiece('3 h one way', '9 km', 4100, 0), isPiece('2 h one way', '6 km return', 2000, 0), isPiece('8 h 30 min - 10 h', '18.5 km', 5700, 0), isPiece('4 h', '7.8 km', 3900, 0)], [true, false, true, false]);
  assert.deepEqual([isPiece('4-5 h one way', '', 1140, 0), isPiece('4 h one way', '', 3300, 0), isPiece('8-10 h return', '', 3100, 0), isPiece('3 days', '', 600, 0)], [true, false, false, false]);
  // Half a loop is no loop, unless it comes back to where it began.
  assert.deepEqual([isPiece('5-6 h', '15 km loop', 8730, 5352), isPiece('3 h', '6.5 km loop', 4300, 101), isPiece('3 days', '32 km loop', 25610, 3611)], [true, false, false]);
});

test('every facility in the guide has a word', () => {
  for (const name of data.facilities) assert.notEqual(facilities([name]), '', name);
  assert.equal(facilities(['Toilets', 'Toilets - flush', 'Water supply', 'Water from stream', 'Heating']), 'Stream water, heating, flush toilets');
});
