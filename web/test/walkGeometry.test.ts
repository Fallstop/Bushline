import assert from 'node:assert/strict';
import { test } from 'node:test';
import { boundsOf, lengthOf, nearBox, segmentIndex, sharesStretch, toLines, walkLines, walkPoint, type LngLat } from '../src/lib/walkGeometry.ts';

// About 1 km east-west at 41° S, as a three-vertex line.
const LAT = -41;
const east = (m: number) => m / (111320 * Math.cos((LAT * Math.PI) / 180));
const north = (m: number) => m / 110574;
const line = (fromM: number, toM: number, offsetN = 0): LngLat[] => [
  [173 + east(fromM), LAT + north(offsetN)],
  [173 + east((fromM + toM) / 2), LAT + north(offsetN)],
  [173 + east(toM), LAT + north(offsetN)],
];

test('the 2026-11-24 Point walk: point, no lines', () => {
  const g = { type: 'Point', coordinates: [172.4, -42.4] };
  assert.equal(walkLines(g), null);
  assert.deepEqual(walkPoint(undefined, g), [172.4, -42.4]);
});

test('the 2026-11-26 line walk: marker wins, else the first vertex', () => {
  const g = { type: 'MultiLineString', coordinates: [line(0, 1000), line(2000, 3000)] };
  assert.equal(walkLines(g)?.length, 2);
  assert.deepEqual(walkPoint([173.5, -41.5], g), [173.5, -41.5]);
  assert.deepEqual(walkPoint(undefined, g), line(0, 1000)[0]);
});

test('a LineString, empty parts, a bad marker and no geometry are tolerated', () => {
  assert.equal(walkLines({ type: 'LineString', coordinates: line(0, 100) })?.length, 1);
  assert.equal(walkLines({ type: 'MultiLineString', coordinates: [[], line(0, 100)] })?.length, 1);
  assert.equal(walkLines({ type: 'MultiLineString', coordinates: [[]] }), null);
  assert.deepEqual(walkPoint(['x', 1], { type: 'Point', coordinates: [1, 2] }), [1, 2]);
  assert.equal(walkPoint(undefined, null), null);
  assert.equal(walkLines(undefined), null);
});

test('lengths and distances in metres', () => {
  assert.ok(Math.abs(lengthOf([line(0, 1000)]) - 1000) < 2);
  assert.ok(Math.abs(toLines([173 + east(500), LAT + north(100)], [line(0, 1000)]) - 100) < 1);
  const near = segmentIndex([line(0, 1000)]);
  assert.ok(Math.abs(near([173 + east(500), LAT + north(25)]) - 25) < 1);
  assert.equal(near([173 + east(500), LAT + north(5000)]), Infinity);
});

test('boxes', () => {
  const b = boundsOf([line(0, 1000)]);
  assert.ok(nearBox([173 + east(500), LAT + north(140)], b, 150));
  assert.ok(!nearBox([173 + east(500), LAT + north(160)], b, 150));
  assert.ok(nearBox(boundsOf([line(1100, 2000)]), b, 150));
});

test('a track the walk runs along shares a stretch', () => {
  const walk = [line(0, 5000)];
  assert.ok(sharesStretch([line(1000, 2000, 10)], walk) > 900);
});

test('a track that only touches the walk end to end, or crosses it, does not', () => {
  const walk = [line(0, 5000)];
  assert.equal(sharesStretch([line(5000, 9000)], walk), 0);
  const crossing: LngLat[] = [[173 + east(2500), LAT - north(2000)], [173 + east(2500), LAT + north(2000)]];
  assert.equal(sharesStretch([crossing], walk), 0);
});

test('a parallel track 100 m away does not', () => {
  assert.equal(sharesStretch([line(0, 5000, 100)], [line(0, 5000)]), 0);
});

test('a short walk on a long track counts by half its own length', () => {
  // 200 m walk wholly on a 10 km track: shares 200 m, needs 100 m.
  assert.ok(sharesStretch([line(0, 10000)], [line(3000, 3200)]) > 150);
});
