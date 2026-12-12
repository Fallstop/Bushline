import { test } from 'node:test';
import assert from 'node:assert/strict';
import { distance, type LngLat } from '../src/lib/geo.ts';
import { LineStops, packLines } from '../src/lib/lineStops.ts';
import { docTrip } from '../src/planner/docTrip.ts';
import { parts } from '../src/planner/terrain.ts';
import { indexOf } from '../src/planner/model.ts';

const place = (lon: number, lat: number) => ({ at: [lon,lat] as LngLat });

test('a stop midway along a piece uses its nearest approach, and gaps never become edges', () => {
  const start = place(173,-41), hut = place(173.25,-41.001), gap = place(173.7,-41), camp = place(173.9,-41.01);
  const lines: LngLat[][] = [[start.at, [173.5,-41], start.at], [[173.9,-41], [173.9,-41.1]]];
  const index = new LineStops([camp, hut, gap, start]);
  const list = index.along(packLines(lines));
  assert.deepEqual(list.map(x => x.place), [start, hut, camp]);
  assert.equal(list[1].piece, 0);
  assert.ok(Math.abs(list[1].along - distance(start.at, lines[0][1])/2) < 1e-5);
  assert.ok(Math.abs(list[1].offset - 111.195) < .01);
  assert.equal(list[2].piece, 1);
  assert.ok(Math.abs(list[2].along - 1111.95) < .01);
  const trip = { ...docTrip('a','A walk',lines)!, guideId:'doc-walk:example' };
  const row = indexOf(trip);
  assert.equal(row.type === 'route' && row.guideId, trip.guideId);
  assert.deepEqual(index.along(packLines(parts(trip.legs))), list);
});

test('coordinates at the date line are neighbours even across the edge of a block', () => {
  const near = place(-180,-44), far = place(0,-44);
  const find = new LineStops([near,far]);
  const west: LngLat = [179.98,-44], east: LngLat = [-179.99,-44];
  const list = find.along(packLines([[],[west],new Array(33).fill(west).concat([east])]));
  assert.equal(list.length, 1);
  assert.equal(list[0].piece, 2);
  assert.ok(Math.abs(list[0].along/distance(west,east) - 2/3) < 1e-9);
  assert.ok(list[0].offset < 1e-6);
  assert.equal(find.along(packLines([[west,[179.999,-44]]]))[0].place,near);
  assert.throws(() => find.along(new Float64Array([100, 1])), RangeError);
  assert.throws(() => find.along(new Float64Array([-2, 1])), RangeError);
});

test('a long line is transferred once, preserves double precision and sorts results by distance along it', () => {
  const line: LngLat[] = Array.from({ length:100_000 }, (_,i) => [171.000001234 + i*.00001,-43]);
  const stops = line.filter((_,i) => i%1329 === 0).map(at => ({ at }));
  const index = new LineStops(stops.slice().reverse());
  const buffer = packLines([line]);
  assert.equal(buffer.length, 200_001);
  const found = index.along(buffer, 1);
  assert.deepEqual(found.map(r => r.place), stops);
  assert.ok(found.every((v,i) => v.offset < 1e-6 && (i === 0 || v.along > found[i-1].along)));
});
