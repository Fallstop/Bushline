import { Reader, Writer } from '../../common/phone/bytes.ts';

/** A fix as it is kept: NZTM metres and seconds. `starts` a new line, after a pause or a gap. */
export interface Point { time: number; e: number; n: number; height: number | null; starts: boolean }

const NONE: Point = { time: 0, e: 0, n: 0, height: null, starts: false };

/** Adds a point to a chunk, in four or five bytes. `before` is the one before it there, no later than it, or null for the first. */
export function writePoint(to: Writer, p: Point, before: Point | null): void {
  const from = before ?? NONE;
  to.varint(Math.max(0, p.time - from.time) * 2 + (p.starts ? 1 : 0)).zigzag(p.e - from.e).zigzag(p.n - from.n);
  if (p.height === null) to.varint(0);
  else {
    const rise = p.height - (from.height ?? 0);
    to.varint(rise < 0 ? -rise * 2 : rise * 2 + 1);
  }
}

/** The points of a chunk, as far as it is whole. */
export function readPoints(chunk: Uint8Array): Point[] {
  const from = new Reader(chunk), points: Point[] = [];
  let last = NONE;
  try {
    while (from.left) {
      const head = from.varint(), e = last.e + from.zigzag(), n = last.n + from.zigzag(), rise = from.varint();
      const height = !rise ? null : (last.height ?? 0) + (rise % 2 ? (rise - 1) / 2 : -rise / 2);
      last = { time: last.time + Math.floor(head / 2), e, n, height, starts: head % 2 === 1 };
      points.push(last);
    }
  } catch { /* Cut short. */ }
  return points;
}

/** `started`, in seconds, is its id. Figures are the watch's own. `given`: Bushline has it in its Library. */
export interface RecordedWalk { started: number; name: string; metres: number; seconds: number; climb: number; descent: number; given?: boolean }

/** A whole walk as Bushline takes it: "LINE" in docs/formats.md. */
export function writeWalk(walk: RecordedWalk, points: Point[]): Uint8Array {
  const to = new Writer().u8(1).str8(walk.name).u32(walk.metres).u32(walk.seconds).u16(walk.climb).u16(walk.descent);
  points.forEach((p, i) => writePoint(to, p, i ? points[i - 1] : null));
  return to.done();
}
