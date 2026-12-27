import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { asked, fill, forget, kept, serve } from './host.ts';
import { Alerts, placeId } from '../common/phone/alerts.ts';
import { Store } from '../common/phone/store.ts';

const MINUTE = 60000;
const HUT = placeId('doc:HUT'), WALK = placeId('doc-walk:abc');
const alert = (heading: string, blocks: unknown, date = '14 July 2026', links?: unknown) => ({ heading, blocks, date, links });
const body = (features: unknown, more = {}) => JSON.stringify({ schemaVersion: 1, dataset: 'doc-guide', checkedAt: '2026-12-27T08:00:00Z', features, ...more });
const features = [
  { id: 'doc:HUT', properties: { alerts: [
    alert('Bridge  out – use the ford', [['p', 'The bridge is “gone”.'], ['li', 'Cross low'], ['x'], ['p', 'View a map (PDF, 41K)'], ['p', 'First published on 2 November 2021. Last reviewed on 14 July 2026.']], undefined, [null, { text: 'View a map (PDF, 41K)' }, { text: 'ford' }]),
    alert('Short', [['p', 'First published on 3 May 2026. It will reopen.']]) ] } },
  { id: 'doc-walk:abc', properties: { alerts: [alert('Short', [['p', 'First published on 3 May 2026. It will reopen.']]), alert('Undated', [['p', 'Soon']], ''), { heading: 7 }, null] } },
  { id: 'doc:NONE', properties: { alerts: [] } }, { id: 'doc:X', properties: null }, { id: 5 }, {}, null,
];

let now = 0;
const open = () => new Alerts('/v1/live/doc-alerts.json', new Store(0), () => now);
beforeEach(() => {
  forget();
  now = 1e12;
  serve((_, headers) => headers['If-None-Match'] === '"1"' ? { status: 304 } : { status: 200, body: body(features), headers: { etag: '"1"' } });
});

test('alerts become plain text, by place', async () => {
  const alerts = open();
  assert.equal(alerts.checkedAt, null);
  assert.deepEqual(alerts.at(HUT), []);
  assert.equal(await alerts.refresh(), true);
  assert.deepEqual(alerts.at(HUT), [
    { heading: 'Bridge out - use the ford', since: '2 Nov 2021', text: 'The bridge is "gone".\n- Cross low' },
    { heading: 'Short', since: '3 May 2026', text: 'First published on 3 May 2026. It will reopen.' },
  ]);
  assert.deepEqual(alerts.at(WALK).map((a) => [a.heading, a.since]), [['Short', '3 May 2026'], ['Undated', '']]);
  assert.deepEqual(alerts.at(placeId('doc:NONE')), []);
  assert.equal(alerts.checkedAt, Date.UTC(2026, 11, 27, 8));
});

test('asks at most every 15 minutes, across starts, and only for news', async () => {
  await Promise.all([open()].map((alerts) => Promise.all([alerts.refresh(), alerts.refresh()])));
  assert.equal(asked.length, 1);
  now += 14 * MINUTE;
  assert.equal(await open().refresh(), false);
  assert.equal(asked.length, 1);
  now += MINUTE;
  const alerts = open();
  assert.equal(await alerts.refresh(), false);
  assert.equal(asked[1].headers['If-None-Match'], '"1"');
  assert.equal(alerts.at(HUT).length, 2);
});

test('a failure clears nothing', async () => {
  await open().refresh();
  for (const answer of [null, { status: 404 }, { status: 503 }, { status: 200, body: '<html>' }, { status: 200, body: body(features, { schemaVersion: 2 }) }, { status: 200, body: 'null' }]) {
    now += 16 * MINUTE;
    serve(() => answer);
    const alerts = open();
    assert.equal(await alerts.refresh(), false);
    assert.equal(alerts.at(HUT).length, 2);
    const before = asked.length;
    await alerts.refresh();
    // With no connection the next chance is taken at once; an answer, even a bad one, counts.
    assert.equal(asked.length > before, answer === null, JSON.stringify(answer));
  }
});

test('alerts that were lost are asked for afresh', async () => {
  await open().refresh();
  kept.set('doc/alerts', '{"notic');
  const alerts = open();
  assert.equal(await alerts.refresh(), true);
  assert.equal(alerts.at(HUT).length, 2);
});

test('with no room to keep them, alerts still show, and the next start asks again', async () => {
  fill();
  const alerts = open();
  assert.equal(await alerts.refresh(), true);
  assert.equal(alerts.at(HUT).length, 2);
  await alerts.refresh();
  assert.equal(asked.length, 1);
  assert.equal(await open().refresh(), true);
});

test('a newer list replaces the old whole', async () => {
  await open().refresh();
  now += 16 * MINUTE;
  serve(() => ({ status: 200, body: body([features[1]]), headers: { etag: '"2"' } }));
  assert.equal(await open().refresh(), true);
  assert.deepEqual(open().at(HUT), []);
  assert.equal(open().at(WALK).length, 2);
});
