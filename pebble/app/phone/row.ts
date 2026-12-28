import type { Writer } from '../../common/phone/bytes.ts';
import { KIND, PLACE } from '../../common/phone/messages.ts';
import { shorten } from '../../common/phone/plain.ts';
import type { RecordedWalk } from './fixes.ts';
import { distanceWords, elapsedWords } from './words.ts';

const NAME = 43;  // bytes that the watch has room for
const DAY = /^(.*), (\w+ \d+ \w+(?:, \d\d:\d\d)?)$/;  // as walkName ends one

/** A place as the watch's lists and cards take it: "A place" in docs/formats.md. */
export interface Row { id: number; kind: number; flags: number; e: number; n: number; height: number | null; name: string; note: string }

export function writeRow(to: Writer, row: Row): Writer {
  return to.u32(row.id).u8(row.kind).u8(row.flags).i32(row.e).i32(row.n).i16(row.height === null ? -32768 : Math.round(row.height)).str8(shorten(row.name, NAME)).str8(row.note);
}

export function walkRow(walk: Pick<RecordedWalk, 'started' | 'name' | 'metres' | 'seconds'>): Row {
  // A long name is cut, and the day is what tells two walks from one hut apart.
  const [, name, day] = DAY.exec(walk.name) ?? [, walk.name, ''];
  const figures = [day, distanceWords(walk.metres), elapsedWords(walk.seconds)].filter((words) => words);
  const note = figures.slice(0, day!.indexOf(':') < 0 ? 3 : 2).join(', ');  // no room for more
  return { id: walk.started, kind: KIND.recorded, flags: PLACE.line, e: 0, n: 0, height: null, name: name!, note };
}
