import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { EN } from '../common/phone/geo.ts';
import * as route from '../common/phone/route.ts';

const golden = JSON.parse(readFileSync(new URL('golden/routes.json', import.meta.url), 'utf8')) as { input: route.Route; hex: string }[];
const full = JSON.parse(readFileSync(new URL('golden/simplified.json', import.meta.url), 'utf8')) as typeof golden;
const hex = (bytes: Uint8Array) => Buffer.from(bytes).toString('hex');
const plain = { climb: 0, descent: 0, minutes: 0, loop: false, heights: [], stops: [], marks: [] };

/** A line that winds, `count` points of 20 m. */
function winding(count: number): EN[] {
  const line: EN[] = [[1600000, 5400000]];
  for (let i = 1; i < count; i++) {
    const turn = Math.sin(i / 3) * 1.5 + Math.sin(i / 50) * 2, [e, n] = line[i - 1];
    line.push([e + 20 * Math.cos(turn), n + 20 * Math.sin(turn)]);
  }
  return line;
}

const apart = ([x, y]: EN, [ax, ay]: EN, [bx, by]: EN) => {
  const dx = bx - ax, dy = by - ay, f = Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy || 1)));
  return Math.hypot(x - ax - f * dx, y - ay - f * dy);
};

test('routes match the walks builder byte for byte', () => {
  assert.ok(golden.length);
  for (const { input, hex: want } of golden) assert.equal(hex(route.encode(input)), want, input.name);
});

test('lines at full detail match it too, and what is along them stays in its place', () => {
  for (const { input, hex: want } of full) {
    const blob = route.encodeSimplified(input), back = route.decode(blob);
    assert.equal(hex(blob), want, input.name);
    // The watch finds a stop by an even scale of the line it has.
    const place = (line: EN[], metres: number, along: number): EN => {
      let left = along * route.lengthOf(line) / metres;
      for (let i = 1; ; i++) {
        const length = Math.hypot(line[i][0] - line[i - 1][0], line[i][1] - line[i - 1][1]);
        if (left <= length || i === line.length - 1) return [0, 1].map((k) => line[i - 1][k] + (line[i][k] - line[i - 1][k]) * Math.min(1, left / length)) as EN;
        left -= length;
      }
    };
    back.stops.forEach((stop, i) => {
      const [e, n] = place(input.points, input.metres, input.stops[i].along), [x, y] = place(back.points, back.metres, stop.along);
      assert.ok(Math.hypot(e - x, n - y) < 25, `${input.name}, ${stop.name}: ${Math.hypot(e - x, n - y)}`);
    });
    if (input.name.startsWith('Straight')) assert.ok(Math.abs(back.stops[1].along - input.stops[1].along) > 50);
  }
});

test('a new name leaves the rest of the blob alone, and never makes it too long', () => {
  const blob = new Uint8Array(Buffer.from(golden[0].hex, 'hex')), back = route.decode(route.renamed(blob, 'Ōtaki'));
  assert.deepEqual(back, { ...route.decode(blob), name: 'Ōtaki' });
  const long = route.encodeSimplified({ ...plain, name: '', metres: 2e6, points: winding(100000), heights: Array(128).fill(-5) });
  assert.ok(route.renamed(long, 'A name of forty letters, or near enough.').length <= 4096);
});

test('a route decodes to what went in, to its unit', () => {
  for (const { input, hex: blob } of golden) {
    const back = route.decode(new Uint8Array(Buffer.from(blob, 'hex')));
    assert.deepEqual({ ...back, name: '', points: [], stops: [] }, { ...input, name: '', points: [], stops: [] });
    assert.ok(input.name.startsWith(back.name));
    back.points.forEach((p, i) => assert.ok(Math.hypot(p[0] - input.points[i][0], p[1] - input.points[i][1]) < 3, input.name));
  }
  assert.throws(() => route.decode(new Uint8Array(Buffer.from(golden[0].hex + '00', 'hex'))), /damaged/);
  assert.throws(() => route.decode(new Uint8Array(Buffer.from(golden[0].hex.slice(0, -2), 'hex'))), RangeError);
});

test('simplifying keeps every point within the tolerance', () => {
  const line = winding(4000);
  for (const tolerance of [5, 20]) {
    const kept = route.simplify(line, tolerance);
    assert.ok(kept.length < line.length / 2 && kept[0] === line[0] && kept[kept.length - 1] === line[line.length - 1]);
    let from = 0;
    for (const p of line) {
      while (from < kept.length - 2 && p === kept[from + 1]) from++;
      assert.ok(apart(p, kept[from], kept[from + 1]) <= tolerance + 1e-6);
    }
  }
  const ring: EN[] = [[0, 0], [100, 0], [100, 100], [0, 0]];
  assert.deepEqual(route.simplify(ring, 5), ring);
});

test('a long line is made to fit, a short one loses 5 m at most', () => {
  const long = route.encodeSimplified({ ...plain, name: 'Te Araroa', metres: 2e6, points: winding(100000), heights: Array(128).fill(-5) });
  assert.ok(long.length <= 4096);
  const back = route.decode(long);
  assert.ok(back.points.length <= 900 && back.points.length > 300, String(back.points.length));
  assert.equal(route.decode(route.encodeSimplified({ ...plain, name: '', metres: 98, points: [[1, 1], [50, 4], [99, 1]] })).points.length, 2);
  assert.throws(() => route.encode({ ...plain, name: '', metres: 0, points: winding(901) }), /too long/);
  assert.throws(() => route.encode({ ...plain, name: '', metres: 0, points: [[0, 0]] }));
});

test('figures past what the format holds stop at its most', () => {
  const most = 65535, ends: EN[] = [[1200000, 4800000], [1700000, 6100000]];
  const back = route.decode(route.encode({ ...plain, name: '', metres: 3e6, climb: 90000, descent: 65535.4, minutes: 70000, points: ends }));
  assert.deepEqual([back.climb, back.descent, back.minutes], [most, most, most]);
});

test('a recording that never left the hut is not a route', () => {
  const still = Array.from({ length: 50 }, (_, i): EN => [1600000 + i % 5, 5400000 + i % 3 / 10]);
  still.push(still[0]);
  assert.throws(() => route.encodeSimplified({ ...plain, name: '', metres: 90, points: still }), /goes nowhere/);
  assert.throws(() => route.encode({ ...plain, name: '', metres: 0.2, points: [[0.4, 0], [0.6, 0]] }), /goes nowhere/);
});

test('too many marks are joined, and still cover what they did', () => {
  const marks = Array.from({ length: 60 }, (_, i) => ({ from: i * 100 + i * i, to: i * 100 + i * i + 50, kind: i % 3 ? 1 : 2 }));
  const back = route.decode(route.encodeSimplified({ ...plain, name: '', metres: 9999, points: [[0, 0], [9999, 0]], marks })).marks;
  assert.ok(back.length === 24, String(back.length));
  for (const mark of marks) assert.ok(back.some((b) => b.kind === mark.kind && b.from <= mark.from && b.to >= mark.to));
  assert.deepEqual(marks[0], { from: 0, to: 50, kind: 2 });
});

test('climb ignores changes of 4 m and less; time is DIN 33466', () => {
  assert.deepEqual(route.climbOf([100, 104, 100, 104, 105, 101, 100]), { climb: 5, descent: 5 });
  assert.deepEqual(route.climbOf([]), { climb: 0, descent: 0 });
  assert.equal(route.minutesFor(4000, 0, 0), 60);
  assert.equal(route.minutesFor(4000, 600, 0), 150);
  assert.equal(route.minutesFor(8000, 300, 500), 180);
});
