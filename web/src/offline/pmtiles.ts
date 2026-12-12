// PMTiles v3. Read just the header and the relevant directories when quoting
// a window. Payloads stay in their original gzip or AVIF representation.
export interface Archive { sha256: string; bytes: number }
export type Block = [id: number, start: number, bytes: number];
export const MAX_TILE = 4 * 1024 * 1024;
const MAX_DIR = 4 * 1024 * 1024;
const invalid = () => Error('The map archive index is invalid.');

export function tileId(z: number, x: number, y: number) {
  if (!Number.isInteger(z) || z < 0 || z > 26 || !Number.isInteger(x) || !Number.isInteger(y) ||
      x < 0 || y < 0 || x >= 2**z || y >= 2**z) throw invalid();
  let id = (4**z - 1)/3;
  for (let level = z-1; level >= 0; level--) {
    const size = 2**level, rx = x & size, ry = y & size;
    id += ((3*rx) ^ ry)*size;
    if (ry === 0) {
      if (rx) { x = size-1-x; y = size-1-y; }
      const old = x; x = y; y = old;
    }
  }
  return id;
}

export async function readBytes(a: Archive, start: number, bytes: number, signal: AbortSignal) {
  const end = start+bytes-1;
  if (!/^[0-9a-f]{64}$/.test(a.sha256) || !Number.isSafeInteger(a.bytes) || !Number.isSafeInteger(start) ||
      !Number.isSafeInteger(end) || start < 0 || bytes <= 0 || bytes > MAX_TILE || end >= a.bytes) throw invalid();
  const etag = '"sha256-'+a.sha256+'"';
  const r = await fetch('/v1/o/'+a.sha256+'.pmtiles', {
    signal:AbortSignal.any([signal,AbortSignal.timeout(20000)]), redirect:'error',
    headers:{ Range:'bytes='+start+'-'+end, 'If-Match':etag },
  });
  if (r.status !== 206 || r.headers.get('content-range') !== 'bytes '+start+'-'+end+'/'+a.bytes ||
      r.headers.get('etag') !== etag || Number(r.headers.get('content-length')) !== bytes || r.headers.has('content-encoding')) {
    await r.body?.cancel();
    throw Error('The map archive did not return the requested range.');
  }
  const buffer = await r.arrayBuffer();
  if (buffer.byteLength !== bytes) throw Error('Incomplete download from a map archive.');
  return buffer;
}

/** Bound decompression even for a bad cached directory or street tile. */
export async function inflate(body: ArrayBuffer, max = 32*1024*1024, signal?: AbortSignal) {
  const reader = new Blob([body]).stream().pipeThrough(new DecompressionStream('gzip'), { signal }).getReader();
  const chunks: Uint8Array[] = [];
  let n = 0;
  for (;;) {
    const chunk = await reader.read();
    if (chunk.done) break;
    n += chunk.value.length;
    if (n > max) { await reader.cancel(); throw invalid(); }
    chunks.push(chunk.value);
  }
  const out = new Uint8Array(n);
  let i = 0;
  for (const chunk of chunks) { out.set(chunk, i); i += chunk.length; }
  return out.buffer;
}

export function directory(buffer: ArrayBuffer) {
  const data = new Uint8Array(buffer);
  let pos = 0;
  function uint() {
    let n = 0;
    for (let factor = 1; factor <= Number.MAX_SAFE_INTEGER; factor *= 128) {
      if (pos >= data.length) throw invalid();
      const b = data[pos++];
      n += (b & 127) * factor;
      if (!Number.isSafeInteger(n)) throw invalid();
      if (b < 128) return n;
    }
    throw invalid();
  }
  const count = uint();
  if (count > 262144 || count*4 > data.length-pos) throw invalid();
  const ids = new Float64Array(count), offsets = new Float64Array(count);
  const runs = new Uint32Array(count), lengths = new Uint32Array(count);
  let last = 0;
  for (let i = 0; i < count; i++) {
    const step = uint();
    if (i > 0 && !step) throw invalid();
    last += step;
    if (!Number.isSafeInteger(last)) throw invalid();
    ids[i] = last;
  }
  for (let i = 0; i < count; i++) {
    const run = uint();
    if (run > 0xffffffff || i+1 < count && ids[i]+run > ids[i+1]) throw invalid();
    runs[i] = run;
  }
  for (let i = 0; i < count; i++) {
    const length = uint();
    if (!length || length > MAX_TILE) throw invalid();
    lengths[i] = length;
  }
  for (let i = 0; i < count; i++) {
    const at = uint();
    if (!at && !i) throw invalid();
    const off = at ? at-1 : offsets[i-1]+lengths[i-1];
    if (!Number.isSafeInteger(off)) throw invalid();
    offsets[i] = off;
  }
  if (pos !== data.length) throw invalid();
  return (id: number) => {
    let lo = 0, hi = count;
    while (lo < hi) {
      const mid = (lo+hi) >> 1;
      if (ids[mid] <= id) lo = mid+1; else hi = mid;
    }
    const i = lo-1;
    if (i < 0 || runs[i] && id-ids[i] >= runs[i]) return;
    return { leaf: !runs[i], offset: offsets[i], bytes:lengths[i] };
  };
}

type Read = typeof readBytes;
export async function locate(a: Archive, ids: number[], vector: boolean, signal: AbortSignal, read: Read = readBytes) {
  const h = new DataView(await read(a,0,127,signal));
  if (h.byteLength !== 127 || new TextDecoder().decode(new Uint8Array(h.buffer,0,7)) !== 'PMTiles' ||
      h.getUint8(7) !== 3 || h.getUint8(98) !== (vector ? 2 : 1) || h.getUint8(99) !== (vector ? 1 : 5)) throw invalid();
  const integer = (i: number) => Number(h.getBigUint64(i,true));
  const root = integer(8), n = integer(16), leaves = integer(40), leafSize = integer(48),
    base = integer(56), payloadSize = integer(64), compression = h.getUint8(97);
  if (root < 127 || !n || n > MAX_DIR || root+n > base || base+payloadSize > a.bytes ||
      (leafSize && (leaves < root+n || leaves+leafSize > base)) || ![1,2].includes(compression)) throw invalid();
  async function entries(offset: number, length: number) {
    const raw = await read(a, offset, length, signal);
    return directory(compression === 1 ? raw : await inflate(raw,MAX_DIR,signal));
  }
  const main = await entries(root,n), blocks: Block[] = [];
  const sections = new Map<number, ReturnType<typeof directory>>();
  for (const id of ids) {
    let entry = main(id);
    for (let depth = 0; entry?.leaf; depth++) {
      if (depth >= 3 || entry.offset + entry.bytes > leafSize) throw invalid();
      let dir = sections.get(entry.offset);
      if (!dir) {
        dir = await entries(leaves+entry.offset,entry.bytes);
        sections.set(entry.offset,dir);
      }
      entry = dir(id);
    }
    if (!entry) continue;
    if (entry.offset + entry.bytes > payloadSize) throw invalid();
    blocks.push([id,base+entry.offset,entry.bytes]);
  }
  return blocks;
}
