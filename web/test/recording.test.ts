import assert from 'node:assert/strict';
import { test } from 'node:test';
import { writeGpx } from '../src/planner/gpx.ts';
import { indexOf, summary } from '../src/planner/model.ts';
import { append, asTrack, duration, emptyWalk, MAX_GAP, PAGE_SIZE, pageIndex, readPages, sample, usable, type Fix } from '../src/recording/trail.ts';

const start = 1700000000000;
const position = (i: number): Fix => ({ at: [176.07 + i / 10000, -38.685], accuracy: 5, time: start + i * 4000 });

test('only recent, accurate, ordered fixes from this session contribute', () => {
  const before = position(0), now = before.time;
  assert.equal(usable(before, now, now), true);
  assert.equal(usable(before, now, now + 1), false);
  assert.equal(usable(before, now + MAX_GAP + 1, now), false);
  assert.equal(usable(before, now - 3000, 0), false);
  for (const accuracy of [-1, 0, 51, NaN, Infinity]) assert.equal(usable({ ...before, accuracy }, now, now), false);
  assert.equal(usable({ ...before, at: [0,0] }, now, now), false);
  const head = { ...emptyWalk('a', now), last: before };
  assert.equal(sample(head, before), undefined);
  assert.equal(sample(head, position(1), position(2).time), undefined);
  assert.equal(sample(head, { ...position(1), at: [176.07001, -38.685] }, now), undefined);
  assert.equal(sample(head, position(1), now)?.split, false);
  const later = { ...position(1), time: now + MAX_GAP + 1 };
  assert.equal(sample(head, later, now)?.split, true);
  assert.equal(sample(head, later, later.time - 1000)?.split, false);
  assert.equal(sample(head, position(1))?.metres, 0);
  assert.equal(sample(head, { ...position(1), at: [173, -42] }, now)?.metres, 0);
});

test('tail rollover, restarts and a gap inside a page preserve every fix without joining runs', async () => {
  let head = emptyWalk('a', start);
  const pages: Float64Array[] = [];
  for (let i = 0; i < 350; i++) {
    const fix = position(i);
    const seen = i === PAGE_SIZE || i === 207 ? undefined : head.last?.time;
    const next = sample(head, fix, seen)!;
    const result = append(head, pages.at(-1) ?? new Float64Array(), next, fix.time - start);
    head = result.head;
    assert.ok(result.page.byteLength <= PAGE_SIZE * 24);
    pages[pageIndex(head.fixes)] = result.page;
  }
  assert.equal(pages.length, 3);
  const track = asTrack(head, pages, 'Above & below', head.updated);
  const runs = track.legs[0].runs;
  assert.deepEqual(runs.map((r) => r.line.length), [128,79,143]);
  assert.deepEqual(runs.flatMap((r) => r.line), Array.from({ length: 350 }, (_, i) => position(i).at));
  assert.equal(runs[2].time?.[0], new Date(position(207).time).toISOString());
  assert.ok(Math.abs(summary(track.legs).metres - head.metres) < 0.00001);
  const row = indexOf(track);
  assert.ok(row.type === 'route');
  assert.equal(row.walk?.fixes, 350);
  assert.equal(row.walk?.segments, 3);
  const gpx = await writeGpx(track).text();
  assert.match(gpx, /Above &amp; below/);
  assert.equal(gpx.match(/<trkseg>/g)?.length, 3);
  assert.equal(gpx.match(/<time>/g)?.length, 350);
  assert.equal(gpx.includes('<wpt'), false);
  assert.throws(() => readPages(head, pages.slice(1)));
  assert.throws(() => readPages(head, [pages[1], pages[0], pages[2]]));
  assert.throws(() => readPages(head, [...pages.slice(0,2), pages[2].slice(0,12)]));
});

test('isolated samples retain their time but do not form a walk or a bridge', () => {
  const head = emptyWalk('a', start);
  const a = append(head, new Float64Array(), sample(head, position(0))!, 0);
  const b = append(a.head, a.page, sample(a.head, position(30))!, 1000);
  assert.equal(b.head.metres, 0);
  assert.throws(() => asTrack(b.head, [b.page], 'Two stops', start));
  const c = append(b.head, b.page, sample(b.head, position(31), position(30).time)!, 5000);
  assert.deepEqual(readPages(c.head, [c.page]).map((r) => r.line.length), [1,2]);
  assert.equal(duration(5000), '00:00:05');
  assert.equal(duration(36_123_999), '10:02:03');
});
