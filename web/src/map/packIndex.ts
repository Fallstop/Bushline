import { sha256 } from '../lib/api';
import { packName, rangeKey } from '../offline/catalog';
import type { TopoPointer } from './topoBoot';

export const MAX_HEADER = 8 << 20;

export function indexSize(pointer: TopoPointer, bytes: Uint8Array) {
  if (bytes.length < 12 || new TextDecoder().decode(bytes.subarray(0,8)) !== 'TOPOPACK') throw Error('Not a Topo pack');
  const n = new DataView(bytes.buffer,bytes.byteOffset).getUint32(8,true);
  if (n < 12 || n > pointer.bytes || n > MAX_HEADER || (pointer.headBytes != null && pointer.headBytes !== n)) {
    throw Error('Invalid Topo header length');
  }
  return n;
}

/** Older pointers only gave the pack size. Their cached response may
 * extend into the first block. The digest covers the exact directory. */
export async function indexBytes(pointer: TopoPointer, bytes: Uint8Array<ArrayBuffer>) {
  const n = indexSize(pointer,bytes);
  if (n > bytes.length) throw Error('Incomplete Topo header');
  const head = bytes.length === n ? bytes : bytes.slice(0,n);
  if (pointer.headSha256 && await sha256(head) !== pointer.headSha256) throw Error('Damaged Topo header');
  return head;
}

/** A concurrent download might already have corrected this entry. */
export async function discardIfSame(cache: Cache, key: string, rejected: Uint8Array) {
  const stored = await (await cache.match(key))?.arrayBuffer();
  if (!stored || stored.byteLength !== rejected.byteLength) return;
  const bytes = new Uint8Array(stored);
  if (bytes.every((b,i) => b === rejected[i])) await cache.delete(key);
}

export const firstRequest = (p: TopoPointer) => Math.min(p.bytes, p.headBytes ?? 256 << 10);

export async function discardIndex(pointer: TopoPointer, head: Uint8Array) {
  try {
    const cache = await caches.open(packName(pointer.url));
    for (const size of new Set([firstRequest(pointer), Math.max(firstRequest(pointer),head.length)])) {
      const path = rangeKey(pointer.url,0,size);
      const current = await (await cache.match(path))?.arrayBuffer();
      if (!current || current.byteLength !== size) continue;
      const bytes = new Uint8Array(current);
      if (bytes.subarray(0,head.length).every((b,i) => b === head[i])) await cache.delete(path);
    }
  } catch { /* Cache storage may be unavailable. */ }
}
