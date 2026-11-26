import assert from 'node:assert/strict';
import { test } from 'node:test';
import { choose, LIVE_MIN_INTERVAL_MS, LiveAlerts, parseLive, type AlertSet } from '../src/lib/liveAlerts.ts';

const alert = (heading: string, extra = {}) => ({ date: '1 December 2026', heading, blocks: [['p', 'text']], ...extra });
const body = (checkedAt: string, features: unknown[] = [{ id: 'doc:HUT', geometry: null, properties: { kind: 'hut', name: 'Hut', alerts: [alert('Live')] } }]) => ({
  schemaVersion: 1,
  dataset: 'doc-guide',
  checkedAt,
  fetchedAt: {},
  attribution: 'DOC',
  features,
});
const release = (checkedAt?: string): AlertSet => ({ checkedAt, byId: new Map([['doc:HUT', { alerts: [alert('Release') as never], fetchedAt: checkedAt }], ['doc:OTHER', { alerts: [alert('Old') as never] }]]) });

/** A fake fetch that answers from a queue and records the headers it was sent. */
function server(...answers: (Response | Error)[]) {
  const sent: Record<string, string>[] = [];
  const fn = async (_url: string, init: RequestInit) => {
    sent.push((init.headers ?? {}) as Record<string, string>);
    const a = answers.shift();
    if (!a || a instanceof Error) throw a ?? new Error('offline');
    return a;
  };
  return { fn, sent };
}
const ok = (b: unknown, etag = '"sha256-a"') => new Response(JSON.stringify(b), { status: 200, headers: { ETag: etag } });

test('parse: only schema 1 doc-guide bodies with a checkedAt and features', () => {
  assert.ok(parseLive(body('2026-12-01T00:00:00Z')));
  assert.equal(parseLive({ ...body('2026-12-01T00:00:00Z'), schemaVersion: 2 }), null);
  assert.equal(parseLive({ ...body('2026-12-01T00:00:00Z'), dataset: 'doc' }), null);
  assert.equal(parseLive({ ...body('nonsense') }), null);
  assert.equal(parseLive({ ...body('2026-12-01T00:00:00Z'), features: 'x' }), null);
  assert.equal(parseLive(null), null);
});

test('parse: every alert is dated by checkedAt; only https links are kept', () => {
  const links = [{ text: 'Map', url: 'https://www.doc.govt.nz/map.pdf' }, { text: 'Bad', url: 'javascript:alert(1)' }, { text: 'Http', url: 'http://x.nz' }];
  const set = parseLive(body('2026-12-01T00:00:00Z', [{ id: 'doc:HUT', geometry: null, properties: { alerts: [alert('A', { links })] } }]))!;
  const a = set.byId.get('doc:HUT')!;
  assert.equal(a.fetchedAt, '2026-12-01T00:00:00Z');
  assert.deepEqual(a.alerts[0].links, [links[0]]);
});

test('precedence: the newer check wins; a tie goes to the live copy', () => {
  const live = parseLive(body('2026-12-01T00:00:00Z'))!;
  assert.equal(choose(release('2026-11-26T06:56:13Z'), live), live);
  assert.equal(choose(release('2026-12-01T00:00:00Z'), live), live);
  const older = parseLive(body('2026-11-20T00:00:00Z'))!;
  assert.equal(choose(release('2026-11-26T06:56:13Z'), older).byId.get('doc:HUT')!.alerts[0].heading, 'Release');
  assert.equal(choose(release('2026-11-26T06:56:13Z'), null).byId.get('doc:HUT')!.alerts[0].heading, 'Release');
  assert.equal(choose(release(undefined), live), live);
});

test('precedence: the live copy replaces the release wholesale', () => {
  const shown = choose(release('2026-11-26T00:00:00Z'), parseLive(body('2026-12-01T00:00:00Z'))!);
  assert.equal(shown.byId.get('doc:OTHER'), undefined);
});

test('fallback: 404, 5xx, network failure and a bad body keep the release alerts', async () => {
  for (const answer of [new Response(null, { status: 404 }), new Response(null, { status: 503 }), new Error('offline'), new Response('{', { status: 200 }), ok({ schemaVersion: 9 })]) {
    const live = new LiveAlerts(server(answer).fn);
    assert.equal(await live.refresh(), false);
    assert.equal(live.copy, null);
    assert.equal(choose(release('2026-11-26T00:00:00Z'), live.copy).byId.get('doc:HUT')!.alerts[0].heading, 'Release');
  }
});

test('a failure never clears a good copy', async () => {
  let now = 0;
  const s = server(ok(body('2026-12-01T00:00:00Z')), new Response(null, { status: 503 }), new Error('offline'), new Response(null, { status: 404 }));
  const live = new LiveAlerts(s.fn, () => now);
  assert.equal(await live.refresh(), true);
  for (let i = 0; i < 3; i++) {
    now += LIVE_MIN_INTERVAL_MS;
    assert.equal(await live.refresh(), false);
    assert.equal(live.copy?.checkedAt, '2026-12-01T00:00:00Z');
  }
});

test('requests: at most one answered per 15 minutes, with If-None-Match; a network failure may retry at once', async () => {
  let now = 0;
  const s = server(ok(body('2026-12-01T00:00:00Z'), '"sha256-a"'), new Response(null, { status: 304 }), new Error('offline'), ok(body('2026-12-02T00:00:00Z'), '"sha256-b"'));
  const kept: string[] = [];
  const live = new LiveAlerts(s.fn, () => now, (_t, etag) => kept.push(etag!));
  assert.equal(await live.refresh(), true);
  assert.equal(await live.refresh(), false); // too soon: not sent
  assert.equal(s.sent.length, 1);
  now += LIVE_MIN_INTERVAL_MS;
  assert.equal(await live.refresh(), false); // 304
  assert.equal(s.sent[1]['If-None-Match'], '"sha256-a"');
  now += LIVE_MIN_INTERVAL_MS;
  assert.equal(await live.refresh(), false); // offline
  assert.equal(await live.refresh(), true); // back online: asks at once
  assert.equal(live.copy?.checkedAt, '2026-12-02T00:00:00Z');
  assert.deepEqual(kept, ['"sha256-a"', '"sha256-b"']);
});

test('restore: a kept copy is used until a newer one arrives, never over a newer one', () => {
  const live = new LiveAlerts(server().fn);
  live.restore(body('2026-12-01T00:00:00Z'), '"sha256-a"');
  assert.equal(live.copy?.checkedAt, '2026-12-01T00:00:00Z');
  live.restore(body('2026-11-01T00:00:00Z'), '"sha256-old"');
  assert.equal(live.copy?.checkedAt, '2026-12-01T00:00:00Z');
  live.restore({ junk: true }, null);
  assert.equal(live.copy?.checkedAt, '2026-12-01T00:00:00Z');
});
