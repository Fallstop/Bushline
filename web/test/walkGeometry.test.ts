import assert from 'node:assert/strict';
import { test } from 'node:test';
import { boundsOf, lengthOf, mainLine, nearBox, pieceOfWalk, segmentIndex, walkIndex, walkOrder, walkStart, sharesStretch, toLines, walkLines, walkPoint, type LngLat } from '../src/lib/walkGeometry.ts';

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

const walkOf = (lines: LngLat[][], marker?: LngLat) => walkIndex(lines, marker);
const rev = (l: LngLat[]) => [...l].reverse();

test('main line: parts stored out of order and reversed are joined end to end', () => {
  const main = mainLine([rev(line(2000, 4000)), line(4000, 6000), rev(line(0, 2000))], [173, LAT]);
  assert.ok(Math.abs(lengthOf([main]) - 6000) < 5);
  assert.deepEqual(main[0], line(0, 2000)[0]);
});

test('main line: a side trip and a stray fragment are left off; the pin sets the direction', () => {
  const spur: LngLat[] = [[173 + east(3000), LAT], [173 + east(3000), LAT + north(500)]];
  const fragment = line(2500, 2600, 5);
  const main = mainLine([fragment, line(3000, 6000), spur, line(0, 3000)], [173 + east(6000), LAT]);
  assert.ok(Math.abs(lengthOf([main]) - 6000) < 5);
  assert.deepEqual(main[0], line(3000, 6000)[2]); // starts at the end by the pin
});

test('pieces of a walk come in order along its main line, whatever order DOC stores the parts in', () => {
  const walk = walkOf([rev(line(2000, 4000)), line(4000, 6000), line(0, 2000)], [173, LAT]);
  const pieces = [line(4000, 6000), line(0, 2000), line(2000, 4000)].map((t) => pieceOfWalk([t], walk)!);
  assert.deepEqual(pieces.map((p) => Math.round(p.along / 1000)), [4, 0, 2]);
  assert.ok(pieces.every((p) => p.shared > 1900));
});

test('a 75 m spur off the walk is not a piece of it', () => {
  const spur: LngLat[] = [[173 + east(3000), LAT], [173 + east(3000), LAT + north(75)]];
  assert.equal(pieceOfWalk([spur], walkOf([line(0, 6000)])), null);
});

test('a short piece wholly on the main line counts; a long track sharing under 150 m does not', () => {
  const walk = walkOf([line(0, 6000)]);
  assert.ok(pieceOfWalk([line(3000, 3120)], walk)); // 120 m, all on the line
  const leaves: LngLat[] = [[173 + east(1000), LAT], [173 + east(1100), LAT], [173 + east(1100), LAT + north(1900)]];
  assert.equal(pieceOfWalk([leaves], walk), null);
  const longer: LngLat[] = [[173 + east(1000), LAT], [173 + east(1200), LAT], [173 + east(1200), LAT + north(1800)]];
  assert.ok(pieceOfWalk([longer], walk));
});

test('walking order: parts with gaps between them follow on from the start', () => {
  // Three parts 300 m apart, stored backwards and out of order.
  const order = walkOrder([rev(line(4600, 6000)), line(0, 2000), rev(line(2300, 4300))], [173, LAT]);
  assert.deepEqual(order[0], line(0, 2000)[0]);
  assert.deepEqual(order[order.length - 1], line(4600, 6000)[2]);
  const walk = walkOf([rev(line(4600, 6000)), line(0, 2000), rev(line(2300, 4300))], [173, LAT]);
  const along = [line(4600, 6000), line(2300, 4300), line(0, 2000)].map((t) => Math.round(pieceOfWalk([t], walk)!.along / 100) * 100);
  assert.ok(along[2] < along[1] && along[1] < along[0], `order ${along}`);
});

test('the walk starts at the extreme end nearer the pin, even when the pin is mid-walk', () => {
  const parts = [line(2300, 4300), line(0, 2000), line(4600, 6000)];
  assert.deepEqual(walkStart(parts, [173 + east(1500), LAT]), line(0, 2000)[0]);
  assert.deepEqual(walkStart(parts, [173 + east(4500), LAT]), line(4600, 6000)[2]);
});

test('a short piece on a side trip, not the main line, is left out; a long side trip sits where it leaves', () => {
  const side: LngLat[] = [[173 + east(3000), LAT], [173 + east(3000), LAT + north(2000)]];
  const walk = walkOf([line(0, 6000), side], [173, LAT]);
  assert.equal(pieceOfWalk([[[173 + east(3000), LAT + north(1000)], [173 + east(3000), LAT + north(1100)]]], walk), null); // 100 m
  const trip = pieceOfWalk([[[173 + east(3000), LAT + north(600)], [173 + east(3000), LAT + north(2000)]]], walk)!;
  assert.ok(trip.along > 3000); // after the main line's first 3 km, where the trip leaves it
});

test('main line: a walk whose parts all have zero length does not throw', () => {
  const dot: LngLat[] = [[170, -43], [170, -43]];
  assert.deepEqual(mainLine([dot], [170.1, -43]), dot);
  assert.ok(walkIndex([dot], [170.1, -43]));
});
