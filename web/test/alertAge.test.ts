import assert from 'node:assert/strict';
import { test } from 'node:test';
import { alertAge } from '../src/lib/alertAge.ts';

const now = new Date('2026-12-01T12:00:00Z');

test('fresh within 3 days of the fetch', () => {
  assert.equal(alertAge('2026-11-29T12:00:00Z', '2026-11-20', now)?.freshness, 'fresh');
  assert.equal(alertAge('2026-11-28T12:00:00Z', undefined, now)?.freshness, 'fresh'); // exactly 3 days
});

test('may be out of date after 3 days, up to 14', () => {
  assert.equal(alertAge('2026-11-28T11:59:00Z', undefined, now)?.freshness, 'aging');
  assert.equal(alertAge('2026-11-17T12:00:00Z', undefined, now)?.freshness, 'aging'); // exactly 14 days
});

test('stale past 14 days', () => {
  assert.equal(alertAge('2026-11-17T11:00:00Z', undefined, now)?.freshness, 'stale');
});

test('fetchedAt wins over the snapshot date', () => {
  const a = alertAge('2026-11-30T00:00:00Z', '2026-11-01', now)!;
  assert.equal(a.at.toISOString(), '2026-11-30T00:00:00.000Z');
  assert.equal(a.freshness, 'fresh');
});

test('old data without fetchedAt falls back to the snapshot date, read as its start', () => {
  const a = alertAge(undefined, '2026-11-24', now)!;
  assert.equal(a.at.toISOString(), '2026-11-24T00:00:00.000Z');
  assert.equal(a.freshness, 'aging');
  assert.equal(alertAge(undefined, '2026-11-10', now)?.freshness, 'stale');
});

test('nothing to go on, or nonsense, gives no age', () => {
  assert.equal(alertAge(undefined, undefined, now), null);
  assert.equal(alertAge('not a date', undefined, now), null);
});

test('a fetch time a little in the future (clock skew) counts as fresh', () => {
  const a = alertAge('2026-12-01T13:00:00Z', undefined, now)!;
  assert.equal(a.days, 0);
  assert.equal(a.freshness, 'fresh');
});

import { alertSince, formatSince, parseDocDate, showChecked } from '../src/lib/alertAge.ts';

const alert = (text: string, date?: string) => ({ date, blocks: [['p', 'Track closed.'] as [string, string], ['p', text] as [string, string]] });

test('an alert dates from when DOC first published it, else its review date', () => {
  assert.equal(alertSince(alert('First published on 3 February 2026. Last reviewed on 11 November 2026.', '11 November 2026'))?.toISOString(), '2026-02-03T00:00:00.000Z');
  assert.equal(alertSince(alert('Reviewed regularly.', '11 November 2026'))?.toISOString(), '2026-11-11T00:00:00.000Z');
  assert.equal(alertSince(alert('Reviewed regularly.')), null);
  assert.equal(parseDocDate('31 Smarch 2026'), null);
});

test('a few days old, the check date shows only beside a recent alert', () => {
  const aging = alertAge('2026-11-25T00:00:00Z', undefined, now);
  assert.equal(showChecked(aging, [new Date('2019-03-01T00:00:00Z')]), false);
  assert.equal(showChecked(aging, [new Date('2019-03-01T00:00:00Z'), new Date('2026-11-10T00:00:00Z')]), true);
  assert.equal(showChecked(aging, [null]), true);
  assert.equal(showChecked(alertAge('2026-11-30T00:00:00Z', undefined, now), [new Date('2026-11-29T00:00:00Z')]), false);
});

test('past 14 days the check date always shows', () => {
  assert.equal(showChecked(alertAge('2026-11-01T00:00:00Z', undefined, now), [new Date('2019-03-01T00:00:00Z')]), true);
});

test('since: the day for recent alerts, the month and year for old ones', () => {
  assert.equal(formatSince(new Date('2026-11-24T00:00:00Z'), now), 'since 24 Nov');
  assert.equal(formatSince(new Date('2019-03-01T00:00:00Z'), now), 'since Mar 2019');
});
