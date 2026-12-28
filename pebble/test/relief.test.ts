import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { test } from 'node:test';
import './host.ts';
import { Reader, Writer } from '../common/phone/bytes.ts';
import { Heights } from '../common/phone/heights.ts';
import { ASK, SORRY, TELL } from '../common/phone/messages.ts';
import type { Radio } from '../common/phone/radio.ts';
import { sendRelief } from '../watchface/phone/relief.ts';

const POSTS = 75, MIDDLE = 37, PART = 64, HEAVY = 5 * PART;
const golden = (name: string) => new URL(`golden/${name}`, import.meta.url);

/** Ground that is as high as `metres` says at each place, in metres east and south of the grid's corner. */
const made = (metres: (e: number, s: number) => number) => Promise.resolve({
  posts: async (x: number, y: number, cols: number, rows: number) =>
    Float32Array.from({ length: cols * rows }, (_, i) => metres((x + i % cols) * 62.5, (y + Math.floor(i / cols)) * 62.5)),
} as unknown as Heights);

const asks = (level: number, x: number, y: number, apart: number) => new Reader(new Writer().u8(level).i32(x).i32(y).u8(apart).done());

/** What the watch is sent, and that as heights, the way src/c/relief.c reads it. */
async function answer(heights: Promise<Heights>, level = 2, x = 20000, y = 40000, apart = 12, most = 8160) {
  const sent: { type: number; body: Uint8Array }[] = [];
  const radio = { most, send: async (type: number, body: Uint8Array) => { sent.push({ type, body }); return true; } } as unknown as Radio;
  await sendRelief(radio, heights, asks(level, x, y, apart));
  assert.equal(sent.length, 1);
  const [{ type, body }] = sent, read = new Reader(body);
  if (type !== TELL.relief) return { type, body, head: [], posts: [] };
  const head = [read.u8(), read.i32(), read.i32(), read.u8()], posts: number[] = [];
  for (let i = 0; i < POSTS * POSTS; i++) {
    const a = i % POSTS ? posts[i - 1] : 0, b = i >= POSTS ? posts[i - POSTS] : 0, c = posts[i - POSTS - 1];
    const guess = i % POSTS && i >= POSTS ? c >= Math.max(a, b) ? Math.min(a, b) : c <= Math.min(a, b) ? Math.max(a, b) : a + b - c : a + b;
    posts.push(guess + read.zigzag());
  }
  assert.equal(read.left, 0);
  const least = Math.min(...posts);
  assert.ok(least >= HEAVY && least < 2 * HEAVY && Math.max(...posts) < 1 << 14);
  return { type, body, head, posts };
}

test('a slope comes back as it is, its contours about as far apart as asked for', async () => {
  // 1320 m up, and 1 in 10 to the east: 1.6 m a pixel, so 12 pixels are 19 m. It goes from 1083 m to 1558 m.
  const { head, posts } = await answer(made((e) => 1320 + (e - 320000) / 10));
  assert.deepEqual(head, [2, 20000, 40000, 12]);
  for (const [i, j] of [[0, 0], [MIDDLE, MIDDLE], [74, 3], [20, 74]]) {
    // The lowest heavy contours are at 910 m and 1010 m, and the watch is to see one of them at 0.
    const metres = 1320 + ((i - MIDDLE) * 4 + 0.5) * 16 / 10;
    assert.ok(Math.abs(posts[j * POSTS + i] - (metres - 910) / 20 * PART) < 0.6, `${i}, ${j}: ${posts[j * POSTS + i]}`);
  }
});

test('contours are never much closer than asked for, on any slope and at any width of the map', async () => {
  for (const level of [0, 1, 2, 3, 4]) {
    for (const steep of [0.02, 0.05, 0.1, 0.3, 0.7]) {
      for (const apart of [12, 16]) {
        const mpp = 4 << level, { posts } = await answer(made((_, s) => 4000 + (s - 40000 * mpp) * steep), level, 20000, 40000, apart);
        const pixels = 4 * PART / Math.abs((posts[70 * POSTS + 9] - posts[4 * POSTS + 9]) / 66);
        assert.ok(pixels > apart * 0.79 && (pixels < apart * 2.1 || steep * mpp * apart < 2), `${pixels} at ${steep}, ${mpp} m a pixel`);
      }
    }
  }
});

test('lakes, the sea and plains do not choose the interval', async () => {
  const hill = (e: number) => e < 320000 ? 0 : (e - 320000) / 5;
  const all = await answer(made((e) => 500 + (e - 320000) / 5)), half = await answer(made(hill));
  const rise = (posts: number[]) => posts[MIDDLE * POSTS + 70] - posts[MIDDLE * POSTS + 50];
  assert.ok(Math.abs(rise(all.posts) - rise(half.posts)) <= 1);
  // A lake above the sea counts as little as that.
  const lake = await answer(made((e) => 300 + Math.max(0, e - 321200) / 5));
  assert.ok(4 * PART / (lake.posts[MIDDLE * POSTS + 72] - lake.posts[MIDDLE * POSTS + 71]) > 12 * 0.79);
  // The first contour is half an interval over the sea.
  assert.equal(half.posts[MIDDLE * POSTS], 2 * HEAVY - PART / 2);
  assert.ok((await answer(made(() => 0))).posts.every((post) => post === 2 * HEAVY - PART / 2));
});

test('a range on a plain does not become black', async () => {
  // A plain with 1 in 200, and a sixth of the ground as steep as 1 in 2.
  const { posts } = await answer(made((e) => 100 + Math.max((e - 320000) / 200, (e - 321500) / 2)));
  const pixels = 4 * PART / (posts[MIDDLE * POSTS + 72] - posts[MIDDLE * POSTS + 71]);
  assert.ok(pixels > 12 * 0.44, `${pixels}`);
});

test('a cliff too high for the watch gets a wider interval', async () => {
  // In too small a part of the ground to count. The gentle part alone would have contours 2 m apart.
  const gentle = (e: number) => (e - 317000) / 400, rise = (posts: number[]) => posts[MIDDLE * POSTS + 60] - posts[MIDDLE * POSTS];
  const alone = rise((await answer(made(gentle))).posts), beside = rise((await answer(made((e) => e < 322200 ? gentle(e) : 3700))).posts);
  assert.ok(beside > 0 && alone > 8 * beside, `${alone}, ${beside}`);
});

test('it always fits in a message', async () => {
  let seed = 1;
  const cliffs = made(() => (seed = seed * 16807 % 2147483647) % 3700);
  assert.ok((await answer(cliffs, 1)).body.length <= 8160);
  assert.ok((await answer(made((e) => e / 200), 1, 20000, 40000, 12, 5700)).body.length <= 5700);
  // Where there is no room for the least of them it says so, and is not at it for ever.
  assert.equal((await answer(cliffs, 1, 20000, 40000, 12, 2000)).type, TELL.sorry);
});

test('only the last request is answered, and one that cannot be is said to be', async () => {
  const types: number[] = [];
  const radio = { most: 8160, send: async (type: number, body: Uint8Array) => { types.push(type, body[0]); return true; } } as unknown as Radio;
  await Promise.all([sendRelief(radio, made(() => 1), asks(1, 9, 9, 12)), sendRelief(radio, made(() => 1), asks(3, 9, 9, 12))]);
  assert.deepEqual(types, [TELL.relief, 3]);
  const { type, body } = await answer(Promise.reject(new Error('No network')));
  assert.deepEqual([type, ...body], [TELL.sorry, ASK.relief, SORRY.noNetwork]);
});

test('real ground is sent as the watch\'s own test has it', async () => {
  const bytes = new Uint8Array(readFileSync(golden('heights.tpk')));
  const read = async (_: string, first: number, last: number) => bytes.slice(first, last + 1);
  const heights = new Heights(read, { url: '/topo/x.tpk', headBytes: new DataView(bytes.buffer).getUint32(12, true) });
  const { body } = await answer(Promise.resolve(heights), 2, 1488000 >> 4, (8192000 - 5374300) >> 4);
  // After a change that is meant: GOLDEN=1 node --test test/relief.test.ts
  if (process.env.GOLDEN) writeFileSync(golden('relief.bin'), body);
  assert.deepEqual(Buffer.from(body), readFileSync(golden('relief.bin')));
});
