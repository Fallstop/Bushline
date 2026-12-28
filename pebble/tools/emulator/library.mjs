// What Bushline's Library has for the watch, as JSON for library.py: of each its id, name, row of a list and route in hex.
//   node tools/emulator/library.mjs DIR             the GPX files there, the newest first. One with times is a recorded walk
//   node tools/emulator/library.mjs KIND ID < HEX   what the phone script has given: "LINE" in docs/formats.md
import { readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { crc32, Reader, Writer } from '../../common/phone/bytes.ts';
import { toNztm } from '../../common/phone/geo.ts';
import { readGpx } from '../../common/phone/gpx.ts';
import { BY_APP, KIND, PLACE } from '../../common/phone/messages.ts';
import { decode, encodeSimplified } from '../../common/phone/route.ts';
import { readPoints } from '../../app/phone/fixes.ts';
import { describe, settled, smoothed } from '../../app/phone/lines.ts';
import { walkRow, writeRow } from '../../app/phone/row.ts';
import { distanceWords, walkWords } from '../../app/phone/words.ts';

const FILE_GATE_M = 8, FIX_GATE_M = 15;  // as routes.ts has them
const hex = (bytes) => Buffer.from(bytes).toString('hex');
const noHeights = () => Promise.reject(new Error('Only those of the line'));

/** `name` is all of it: that of a walk has its day too, which the row has in its note. */
const entry = (when, name, row, route) =>
  ({ id: row.id, kind: row.kind, when, name, row: hex(writeRow(new Writer(), { ...row, flags: BY_APP | PLACE.line }).done()), route: hex(route) });

function saved(id, when, route) {
  const { name, metres, minutes, points: [[e, n]] } = decode(route);
  const row = { id: id ?? crc32(route), kind: KIND.route, e: Math.round(e), n: Math.round(n), height: null, name, note: `${distanceWords(metres)}, ${walkWords(minutes)}` };
  return entry(when, name, row, route);
}

async function recorded(started, seconds, line, told) {
  const route = await describe(smoothed(settled(line, FIX_GATE_M)), noHeights, { ...told, loops: true });
  return entry(started, told.name, walkRow({ started, name: told.name, metres: route.metres, seconds }), encodeSimplified(route));
}

async function fromFile(path) {
  const text = readFileSync(path, 'utf8'), { name, lines } = readGpx(text), out = [];
  for (const one of lines) {
    const told = { name: one.name || name || basename(path, '.gpx') };
    const line = { points: one.points.map((p) => toNztm(p.at)), heights: one.points.map((p) => p.height), breaks: one.breaks };
    const times = lines.length === 1 ? [...text.matchAll(/<time>([^<]+)<\/time>\s*(?=[^]*?<\/trkpt>)/g)].map((time) => Date.parse(time[1]) / 1000) : [];
    if (times.length > 1) out.push(await recorded(Math.floor(times[0]), times[times.length - 1] - times[0], line, told));
    else out.push(saved(null, statSync(path).mtimeMs / 1000, encodeSimplified(await describe(settled(line, FILE_GATE_M), noHeights, { ...told, loops: true }))));
  }
  return out;
}

async function given(kind, id, bytes) {
  if (kind) return saved(id, Date.now() / 1000, bytes);
  const from = new Reader(bytes), version = from.u8(), name = from.str8(), metres = from.u32(), seconds = from.u32();
  if (version !== 1) throw new Error(`A walk of version ${version}`);
  from.take(4);
  const points = readPoints(from.take(from.left)), breaks = points.map((p, i) => i && p.starts ? i : 0).filter(Boolean);
  return recorded(id, seconds, { points: points.map((p) => [p.e, p.n]), heights: points.map((p) => p.height), breaks }, { name, metres });
}

const [what, id] = process.argv.slice(2);
const all = id ? await given(+what, +id, new Uint8Array(Buffer.from(readFileSync(0, 'utf8'), 'hex')))
  : (await Promise.all(readdirSync(what).filter((file) => file.endsWith('.gpx')).map((file) => fromFile(join(what, file))))).flat().sort((a, b) => b.when - a.when);
writeFileSync(1, JSON.stringify(all));
process.exit();  // for lines.ts would wait on for the heights
