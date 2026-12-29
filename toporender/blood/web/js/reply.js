// The other end of `Reply.Host`: a call fills a fresh buffer, part after part, or says why it could not.

import { call, imports, memory, text } from './load.js';

let bytes, filled, refusal;

/** Buffers of tiles that the page is through with. Writing into fresh memory takes several times as long. */
const spares = [];
let idle;
const SPARES = 2, SPARE_MS = 10_000;
/** Frees a buffer now. A worker with nothing to do may not collect its garbage for minutes. */
const free = (buffer) => buffer.transfer?.(0);

/** Replies at least this long have room to spare, in quarters of a power of two, so that the next tile fits too. */
const LONG = 1 << 16;

/** Take a buffer back for a reply to come. */
export function giveBack(buffer) {
  spares.push(buffer);
  spares.sort((a, b) => a.byteLength - b.byteLength);
  if (spares.length > SPARES) free(spares.shift());
  clearTimeout(idle);
  idle = setTimeout(() => { spares.splice(0).forEach(free); }, SPARE_MS);
}

function room(len) {
  if (len < LONG) return new ArrayBuffer(len);
  const at = spares.findIndex((spare) => spare.byteLength >= len);
  if (at >= 0) return spares.splice(at, 1)[0];
  const step = 2 ** (29 - Math.clz32(len));
  return new ArrayBuffer(Math.ceil(len / step) * step);
}

Object.assign(imports.env, {
  host_reply_open(len) {
    bytes = new Uint8Array(room(len >>> 0), 0, len >>> 0);
    filled = 0;
  },
  host_reply_part(at, count, size) {
    const len = (count >>> 0) * size;
    if (len) bytes.set(new Uint8Array(memory(), at >>> 0, len), filled);
    filled += len;
  },
  host_reply_refuse(at, len) { refusal = text(at, len); },
});

/** Call an export that may refuse, and throw its reason if it does. */
export function ask(name, ...args) {
  bytes = refusal = undefined;
  const result = call(name, ...args);
  if (refusal !== undefined) throw Error(refusal);
  return result;
}

/** What the last call replied. Its buffer, which may be longer, is the caller's alone, so it can be transferred. */
export function reply() {
  if (!bytes || filled !== bytes.length) throw Error('Incomplete reply from the Topo module');
  const whole = bytes;
  bytes = undefined;
  return whole;
}
