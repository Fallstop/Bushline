// A walk as the watch and the phone's GPS tell of it, for the tests of what is recorded.
import { Reader, Writer } from '../common/phone/bytes.ts';
import { fromNztm, type EN } from '../common/phone/geo.ts';
import type { Place } from '../common/phone/where.ts';
import type { Walks } from '../app/phone/walks.ts';

export const DAWN = Date.UTC(2026, 11, 26, 18) / 1000; // Sunday 27 December, 7 in the morning

export const walkBody = (state: number, started: number, figures = [0, 0, 0, 0]) =>
  new Writer().u8(state).u32(started).u32(figures[0]).u32(figures[1]).u16(figures[2]).u16(figures[3]).done();
export const told = (walks: Walks, state: number, started: number, figures?: number[]) => walks.told(new Reader(walkBody(state, started, figures)));

export function at([e, n]: EN, time: number, accuracy = 8): Place {
  const [lon, lat] = fromNztm([e, n]);
  return { e: Math.round(e), n: Math.round(n), lon, lat, accuracy, height: null, speed: null, course: null, time };
}

/** A path that winds about, `metres` along. */
export const path = (metres: number): EN => [1240000 + metres * 0.8 + 60 * Math.sin(metres / 90), 5030000 + metres * 0.5 + 60 * Math.cos(metres / 70)];
