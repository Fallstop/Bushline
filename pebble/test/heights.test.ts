import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { EN } from '../common/phone/geo.ts';
import { Heights } from '../common/phone/heights.ts';

const golden = (name: string) => readFileSync(new URL(`golden/${name}`, import.meta.url));
const bytes = new Uint8Array(golden('heights.tpk'));
const headBytes = new DataView(bytes.buffer, bytes.byteOffset).getUint32(12, true);

function open(answer = (range: Uint8Array) => range) {
  const ranges: string[] = [];
  const read = async (_: string, first: number, last: number) => {
    ranges.push(`${first}-${last}`);
    return answer(bytes.slice(first, last + 1));
  };
  return { ranges, heights: new Heights(read, { url: '/topo/x.tpk', headBytes }) };
}

test('heights match the builder exactly and the finest tiles closely', async () => {
  const rows: number[][] = JSON.parse(golden('heights.json').toString());
  const { heights } = open(), errors: number[] = [];
  for (const [E, N, metres, finest] of rows) {
    const height = await heights.heightAt(E, N);
    assert.ok(Math.abs(height! - metres) < 0.001, `${E} ${N}: ${height}, not ${metres}`);
    errors.push(Math.abs(height! - finest));
  }
  errors.sort((a, b) => a - b);
  assert.ok(errors[errors.length >> 1] < 2, `median error ${errors[errors.length >> 1]} m`);
});

test('the ground is continuous across block and page edges', async () => {
  const { heights } = open();
  for (const [E, N] of [[1488000, 5374321], [1492345, 5376000], [1488000, 5376000]]) {
    const near = await heights.profile([[E - 0.5, N + 0.5], [E + 0.5, N - 0.5]], 3);
    assert.ok(Math.max(...near as number[]) - Math.min(...near as number[]) < 1, String(near));
  }
});

test('the posts themselves are what lies between them is made of, across blocks too', async () => {
  const { heights } = open(), x = 1487000 / 62.5, y = (8192000 - 5377000) / 62.5;
  const posts = await heights.posts(x, y, 40, 30);
  for (const [i, j] of [[0, 0], [15, 15], [16, 16], [39, 29], [16, 3]]) {
    const metres = await heights.heightAt((x + i) * 62.5, 8192000 - (y + j) * 62.5);
    assert.ok(Math.abs(posts[j * 40 + i] - metres!) < 0.001, `${i}, ${j}: ${posts[j * 40 + i]}, not ${metres}`);
  }
  assert.ok((await heights.posts(1800000 / 62.5, y, 3, 3)).every((metres) => metres === 0));
});

test('the sea is 0 m near land, and nothing is known beyond', async () => {
  const { heights } = open();
  assert.equal(await heights.heightAt(1472100, 5383900), 0);
  assert.equal(await heights.heightAt(1471000, 5383900), undefined);
  assert.equal(await heights.heightAt(1800000, 5383900), undefined);
});

test('a profile is evenly spaced, ends at the ends and reads each block once', async () => {
  const { heights, ranges } = open();
  const line: EN[] = [[1482000, 5377000], [1490000, 5377000], [1490000, 5371000]];
  const profile = await heights.profile(line, 8);
  assert.equal(ranges.length, 1 + 2 + 3, 'the head, two pages and three blocks');
  const places: EN[] = [0, 2, 4, 6, 8].map((km): EN => [1482000 + km * 1000, 5377000]);
  for (const south of [2, 4, 6]) places.push([1490000, 5377000 - south * 1000]);
  assert.deepEqual(profile, await Promise.all(places.map(([E, N]) => heights.heightAt(E, N))));
  assert.equal(new Set(ranges).size, ranges.length);
});

test('a profile has gaps where there is no data', async () => {
  const profile = await open().heights.profile([[1464000, 5374000], [1493097, 5369225]], 5);
  assert.equal(profile[0], undefined);
  assert.ok(profile[4]! > 200);
});

test('a line that goes nowhere still has a height', async () => {
  const { heights } = open(), place: EN = [1493097, 5369225];
  const metres = await heights.heightAt(...place);
  assert.deepEqual(await heights.profile([place], 2), [metres, metres]);
  assert.deepEqual(await heights.profile([place, place, place], 1), [metres]);
});

test('a line of no points has no heights', async () => {
  assert.deepEqual(await open().heights.profile([], 128), []);
});

test('a line that doubles back reads the same both ways', async () => {
  const { heights, ranges } = open();
  const profile = await heights.profile([[1482000, 5377000], [1490000, 5371000], [1482000, 5377000]], 9);
  assert.deepEqual(profile, [...profile].reverse());
  assert.ok(profile.every((metres) => metres !== undefined));
  assert.equal(new Set(ranges).size, ranges.length);
});

test('a long line reads four blocks at a time, and stops when the connection goes', async () => {
  const line: EN[] = [[1473000, 5377000], [1495000, 5377000], [1495000, 5375000], [1473000, 5375000]];
  let live = 0, most = 0;
  const slow = (range: Uint8Array): any => {
    most = Math.max(most, ++live);
    return new Promise((resolve) => { setTimeout(() => { live--; resolve(range); }, 1); });
  };
  const whole = open(slow);
  await whole.heights.profile(line, 40);
  assert.equal(whole.ranges.length, 1 + 2 + 6, 'the head, two pages and six blocks');
  assert.equal(most, 4);

  let left = 3;
  const cut = open((range) => { if (left-- > 0) return range; throw Error('No connection'); });
  await assert.rejects(cut.heights.profile(line, 40), /No connection/);
  await new Promise((resolve) => { setTimeout(resolve, 5); });
  assert.ok(cut.ranges.length <= 3 + 4, String(cut.ranges));
});

test('a damaged block is an error, not a height', async () => {
  for (const damage of [(b: Uint8Array) => b.fill(0), (b: Uint8Array) => b.fill(255), (b: Uint8Array) => b.fill(0, 4000)]) {
    let reads = 0;
    const { heights } = open((range) => ++reads === 3 ? damage(range) : range);
    await assert.rejects(heights.heightAt(1493097, 5369225), /damaged/);
  }
});
