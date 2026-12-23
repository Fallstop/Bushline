// The header of a pack, checked, from the cache or the network. For the page and for the tile workers.

import { packRange } from './packCache';
import { discardIndex, firstRequest, indexBytes, indexSize, MAX_HEADER } from './packIndex';
import type { TopoPointer } from './topoBoot';

/** Fetch once for current packs, twice if the first range of a legacy pack was too short. */
export async function packHead(pointer: TopoPointer): Promise<Uint8Array<ArrayBuffer>> {
  const size = firstRequest(pointer);
  if (!/^\/topo\/[\w.-]+\.tpk$/.test(pointer.url) || !Number.isSafeInteger(pointer.bytes) ||
      !Number.isSafeInteger(size) || size > MAX_HEADER || size < 12) throw new Error('Invalid Topo pack pointer');
  const request = (n: number) => packRange(pointer.url,0,n,AbortSignal.timeout(20000));
  const first = await request(size);
  let n: number;
  try { n = indexSize(pointer,first.bytes); }
  catch (err) {
    if (first.cached) await discardIndex(pointer,first.bytes);
    throw err;
  }
  const full = n <= size ? first : await request(n);
  let head: Uint8Array<ArrayBuffer>;
  try {
    head = await indexBytes(pointer,full.bytes);
    if (head.length !== n) throw Error('Inconsistent Topo header');
  } catch (err) {
    if (full.cached) await discardIndex(pointer,full.bytes);
    throw err;
  }
  // Finish writing before a failed WASM decode could discard the response.
  await Promise.all([full.keep(),full !== first && first.keep()]).catch(() => {});
  return head;
}
