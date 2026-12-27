import type { Writer } from '../../common/phone/bytes.ts';
import { shorten } from '../../common/phone/plain.ts';

const NAME = 43;  // bytes that the watch has room for

/** A place as the watch's lists and cards take it: "A place" in docs/formats.md. */
export interface Row { id: number; kind: number; flags: number; e: number; n: number; height: number | null; name: string; note: string }

export function writeRow(to: Writer, row: Row): Writer {
  return to.u32(row.id).u8(row.kind).u8(row.flags).i32(row.e).i32(row.n).i16(row.height === null ? -32768 : Math.round(row.height)).str8(shorten(row.name, NAME)).str8(row.note);
}
