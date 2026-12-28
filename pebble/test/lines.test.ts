import { forget, serve } from './host.ts';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { Reader, Writer } from '../common/phone/bytes.ts';
import { Files } from '../common/phone/files.ts';
import type { EN, LngLat } from '../common/phone/geo.ts';
import { ROUTE, TELL } from '../common/phone/messages.ts';
import type { Radio } from '../common/phone/radio.ts';
import { encodeSimplified, type Mark } from '../common/phone/route.ts';
import { Store } from '../common/phone/store.ts';
import { describe } from '../app/phone/lines.ts';
import { Routes } from '../app/phone/routes.ts';
import type { Spot } from '../app/phone/stops.ts';
import type { Walks } from '../app/phone/walks.ts';

/** `spots` are far out at sea, where none of the script's own places are. */
export interface Line { name: string; points: EN[]; breaks: number[]; metres?: number; finish?: string; loops: boolean; marks: Mark[]; spots: Spot[]; hex?: string }
/** `runs` of longitude, latitude and milliseconds. */
export interface Walked { name: string; runs: [number, number, number][][]; hex?: string }

const none = async () => { throw new Error('No signal'); };
const hex = (bytes: Uint8Array) => Buffer.from(bytes).toString('hex');

export async function described({ name, points, breaks, metres, finish, loops, marks, spots }: Line): Promise<string> {
  return hex(encodeSimplified(await describe({ points, breaks, heights: points.map(() => null) }, none, { name, metres, finish, loops, marks, waypoints: spots })));
}

export async function wentBack({ runs }: Walked): Promise<string> {
  forget();
  serve(() => null);
  const fixes = runs.flat().map(([lon, lat, time]) => ({ at: [lon, lat] as LngLat, height: null, time }));
  const breaks = runs.slice(1).map((_, i) => runs.slice(0, i + 1).flat().length);
  let answer = '';
  const radio = { send: async (type: number, body: Uint8Array) => { assert.equal(type, TELL.route); answer = hex(body.subarray(5)); return true; } } as unknown as Radio;
  const store = new Store(1e6), walks = { all: () => [], line: () => ({ fixes, breaks }) } as unknown as Walks;
  await new Routes(radio, new Files(store, () => {}), store, walks, () => 0).ask(new Reader(new Writer().u8(ROUTE.back).u32(1).done()));
  return answer;
}

// The Android app makes the same routes of the same lines: WatchLineTest.kt reads this file too.
test('lines become the golden routes', async () => {
  const golden = JSON.parse(readFileSync(new URL('golden/lines.json', import.meta.url), 'utf8')) as { lines: Line[]; walks: Walked[] };
  for (const line of golden.lines) assert.equal(await described(line), line.hex, line.name);
  for (const walk of golden.walks) assert.equal(await wentBack(walk), walk.hex, walk.name);
});
