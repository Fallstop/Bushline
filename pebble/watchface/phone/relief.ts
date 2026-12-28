// The shape of the ground around a place, for contours that suit it (pebble/docs/formats.md, "RELIEF").
import { type Reader, Writer } from '../../common/phone/bytes.ts';
import { type Heights, SPACING } from '../../common/phone/heights.ts';
import { ASK, SORRY, TELL } from '../../common/phone/messages.ts';
import type { Radio } from '../../common/phone/radio.ts';

// As in src/c/relief.c. The posts we send lie in a square, the place in its middle.
const POSTS = 75, BETWEEN = 4, PART = 64;
const HEAVY = 5 * PART;                      // from one heavy contour to the next
const HIGHEST = 1 << 14;                     // of what is sent
const RIM = 130;                             // pixels from the middle of the screen
const INTERVALS = [2, 5, 10, 20, 50, 100, 200, 500, 1000];  // the heights go by 2 m
const SOFT_PX = 1.8, SOFT_M = 44;            // how far the ground is smoothed: for the eye, and as the heights are 62.5 m apart
const REACH = 2.5;                           // of the smoothing, in that
const FLAT = 0.0005;                         // the slope under which it is a lake, or as good as one
// Of the ground, this part is less steep than a slope on which contours are no closer than this part of `apart`.
const CLOSEST = [[0.6, 0.8], [0.9, 0.45], [0.97, 0.25]];

/** Metres at our posts, row by row, around a pixel of the map at `mpp` metres a pixel. */
async function ground(heights: Heights, mpp: number, x: number, y: number): Promise<Float32Array> {
  const soft = Math.sqrt((SOFT_PX * mpp) ** 2 + SOFT_M ** 2) / SPACING, reach = Math.ceil(soft * REACH);
  /** Where our post `i` lies among those of the heights. */
  const at = (middle: number, i: number) => (middle + (i - (POSTS - 1) / 2) * BETWEEN + 0.5) * mpp / SPACING;
  const left = Math.floor(at(x, 0)) - reach, top = Math.floor(at(y, 0)) - reach;
  const side = Math.ceil(at(x, POSTS - 1) - at(x, 0)) + 2 * reach + 2;
  const posts = await heights.posts(left, top, side, side);
  const down = sample(posts, side, (i) => at(y, i) - top, soft, reach);
  return sample(down, POSTS, (i) => at(x, i) - left, soft, reach);
}

/** Smooths each of `columns` columns and takes it at our posts. Columns become rows. */
function sample(from: Float32Array, columns: number, at: (i: number) => number, soft: number, reach: number): Float32Array {
  const to = new Float32Array(columns * POSTS);
  for (let i = 0; i < POSTS; i++) {
    const middle = at(i), first = Math.ceil(middle - reach), weights: number[] = [];
    for (let j = first; j <= middle + reach; j++) weights.push(Math.exp(-(((j - middle) / soft) ** 2) / 2));
    const all = weights.reduce((a, b) => a + b);
    for (let c = 0; c < columns; c++) {
      let sum = 0;
      for (let k = 0; k < weights.length; k++) sum += weights[k] * from[(first + k) * columns + c];
      to[c * POSTS + i] = sum / all;
    }
  }
  return to;
}

/** The least interval that leaves about `apart` pixels between contours. */
function interval(metres: Float32Array, mpp: number, apart: number): number {
  const slopes: number[] = [], middle = (POSTS - 1) / 2;
  for (let j = 1; j < POSTS - 1; j++) {
    for (let i = 1; i < POSTS - 1; i++) {
      const at = j * POSTS + i;
      if (Math.hypot(i - middle, j - middle) * BETWEEN > RIM || metres[at] < 1) continue;
      const slope = Math.hypot(metres[at + 1] - metres[at - 1], metres[at + POSTS] - metres[at - POSTS]) / (2 * BETWEEN);
      if (slope > FLAT * mpp) slopes.push(slope);
    }
  }
  if (!slopes.length) return INTERVALS[0];
  slopes.sort((a, b) => a - b);
  // Rather too few contours than too many, for the time is read through them. Where a range stands
  // on a plain it is the range that counts.
  const least = Math.max(...CLOSEST.map(([part, close]) => slopes[Math.floor(slopes.length * part)] * apart * close));
  return INTERVALS.find((metres) => metres >= least) ?? INTERVALS[INTERVALS.length - 1];
}

/**
 * What the watch is sent: each post in parts of the interval, as what it is off from a guess by those before it.
 * Nothing if that is over `room` bytes, or too high for the watch.
 */
function pack(metres: Float32Array, every: number, room: number): Uint8Array | null {
  // A contour half an interval up is the first, clear of the shore.
  const posts = Int32Array.from(metres, (height) => Math.round((Math.max(height, 0) / every - 0.5) * PART));
  // Only where the heavy ones are is of use, not how high it all lies.
  const lowest = (Math.floor(posts.reduce((a, b) => Math.min(a, b)) / HEAVY) - 1) * HEAVY, body = new Writer();
  for (let j = 0, at = 0; j < POSTS; j++) {
    for (let i = 0; i < POSTS; i++, at++) {
      if ((posts[at] -= lowest) >= HIGHEST) return null;
      const a = i ? posts[at - 1] : 0, b = j ? posts[at - POSTS] : 0;
      let guess = a + b;
      if (i && j) {
        const c = posts[at - POSTS - 1], least = Math.min(a, b), most = Math.max(a, b);
        guess = c >= most ? least : c <= least ? most : guess - c;
      }
      body.zigzag(posts[at] - guess);
    }
  }
  const all = body.done();
  return all.length > room ? null : all;
}

/** The last request, which takes the place of those before it. */
let latest: Reader;

export async function sendRelief(radio: Radio, heights: Promise<Heights>, body: Reader): Promise<void> {
  latest = body;
  const level = body.u8(), x = body.i32(), y = body.i32(), apart = body.u8(), mpp = 4 << level;
  const head = new Writer().u8(level).i32(x).i32(y).u8(apart);
  try {
    const metres = await ground(await heights, mpp, x, y);
    // Cliffs could be too much at the first.
    let posts: Uint8Array | null = null;
    for (let at = INTERVALS.indexOf(interval(metres, mpp, apart)); !posts; at++) {
      if (at === INTERVALS.length) throw new Error('No room for it');
      posts = pack(metres, INTERVALS[at], radio.most - head.length);
    }
    if (latest === body) await radio.send(TELL.relief, head.put(posts).done());
  } catch {
    if (latest === body) await radio.send(TELL.sorry, new Writer().u8(ASK.relief).u8(SORRY.noNetwork).done());
  }
}
