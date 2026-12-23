// Compare two modules' answers about offline maps, bit for bit, on random and awkward input.
//   node web/tests/coverage.mjs PKG OTHER_PKG PACK [ROUNDS]
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { openPack } from './packs.mjs';

const [pkg, other, path, rounds = '2000'] = process.argv.slice(2);
const [ours, theirs] = await Promise.all([pkg, other].map(async (folder) => {
  const module = await import(resolve(folder, 'topo_web.js'));
  module.initSync({ module: readFileSync(join(folder, 'topo_web_bg.wasm')) });
  return module;
}));
const { head } = openPack(path);

let seed = 20_261;
const random = () => {
  seed = seed + 0x6d2b79f5 | 0;
  let t = Math.imul(seed ^ seed >>> 15, 1 | seed);
  t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
  return ((t ^ t >>> 14) >>> 0) / 2 ** 32;
};
const pick = (list) => list[Math.floor(random() * list.length)];
const lng = () => 165 + 15 * random(), lat = () => -48 + 14 * random();

const tally = {};
const note = (what, result) => { (tally[what] ??= {})[result] = (tally[what][result] ?? 0) + 1; };
/** Run both; they must agree on the bits, or both refuse. */
function same(what, ...args) {
  const [a, b] = [ours, theirs].map((module) => {
    try { return { value: module[what](...args) }; } catch (err) { return { error: String(err?.message ?? err) }; }
  });
  if (a.error !== undefined || b.error !== undefined) {
    if (a.error === undefined || b.error === undefined) return note(what, `DIFFERS: ${a.error ?? 'answer'} | ${b.error ?? 'answer'}`);
    return note(what, a.error === b.error ? 'same refusal' : `both refuse: ${a.error} | ${b.error}`);
  }
  const equal = typeof a.value === 'boolean' ? a.value === b.value : Buffer.from(a.value.buffer).equals(Buffer.from(b.value.buffer, b.value.byteOffset, b.value.byteLength));
  // Two cosines may round apart in the last bit; a thousandth of a millimetre is 1e-11 degrees.
  const near = !equal && a.value.length === b.value.length && a.value.every((v, i) => Math.abs(v - b.value[i]) < 1e-11);
  note(what, near ? 'equal but for rounding' : !equal ? 'DIFFERS' : a.value === false || a.value.length === 0 ? 'equal, empty' : 'equal');
  return a.value;
}

/** A walk of a few runs, with bends, gaps and the odd bad point. */
function route() {
  const xy = [], step = pick([0.0005, 0.005, 0.05, 0.4]);
  for (let run = pick([1, 1, 2, 4]); run > 0; run--) {
    let x = lng(), y = lat(), heading = random() * 2 * Math.PI;
    for (let n = pick([1, 2, 3, 12, 80, 600]); n > 0; n--) {
      xy.push(x, y);
      heading += (random() - 0.5) * pick([0, 0.3, 3]);
      x += step * random() * Math.cos(heading);
      y += step * random() * Math.sin(heading);
    }
    if (run > 1) xy.push(NaN, NaN);
  }
  if (random() < 0.05) xy[Math.floor(random() * xy.length)] = pick([NaN, Infinity, 0, 181, -91]);
  if (random() < 0.03) xy.pop();
  return new Float64Array(xy);
}

function polygon() {
  const n = pick([0, 2, 3, 4, 7, 30, 512, 513]), x = lng(), y = lat(), size = pick([0.001, 0.05, 1, 6]);
  const xy = Array.from({ length: n }, () => [x + size * (random() - 0.5), y + size * (random() - 0.5)]).flat();
  if (random() < 0.05 && n) xy[Math.floor(random() * xy.length)] = pick([NaN, Infinity, -Infinity, 1e300, 180, -181, 86]);
  if (random() < 0.03) xy.pop();
  return new Float64Array(xy);
}

for (let i = 0; i < Number(rounds); i++) {
  const [x, y, size] = [lng(), lat(), pick([0, 0.001, 0.05, 1, 10])];
  same('tiles_in', head, x, y, x + size * random(), y + size * random());
  const outline = same('trip_outline', route());
  if (outline?.length) same('tiles_under', head, outline);
  same('tiles_under', head, polygon());
}
for (const odd of [NaN, Infinity, -Infinity, 0, -0, 180, -180, 90, 1e300]) {
  for (let i = 0; i < 4; i++) same('tiles_in', head, ...[166, -48, 179, -34].map((v, k) => k === i ? odd : v));
}
same('tiles_in', head, -180, -90, 180, 90);
same('tiles_in', head, 175, -40, 174, -41);

same('valid_index', head);
for (let i = 0; i < Number(rounds) / 4; i++) {
  same('valid_index', head.subarray(0, Math.floor(random() * (random() < 0.5 ? head.length : 100))));
  const bad = head.slice();
  // Half of the damage in the first bytes, where each has a meaning, and half in the index and the style.
  for (let n = pick([1, 1, 2, 8]); n > 0; n--) bad[Math.floor(random() * (random() < 0.5 ? 64 : bad.length))] = Math.floor(random() * 256);
  // A header has no checksum, so how much of the damage shows is up to each decoder.
  const [a, b] = [ours, theirs].map((module) => module.valid_index(bad));
  note('damaged headers', `${a ? 'read' : 'refused'}, by the other ${b ? 'read' : 'refused'}`);
}
console.dir(tally, { depth: 3 });
process.exitCode = JSON.stringify(tally).includes('DIFFERS') ? 1 : 0;
