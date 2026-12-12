import { sha256 } from '../lib/api';
import { parallel } from './elevation';
import { rangeBatches } from './geometry';
import { keyOf, MAP_TILES, type Sheet } from './layers';
import { readBytes } from './pmtiles';

/** Merge adjacent payloads on the wire. Store them separately so another
 * shape can reuse a single tile, and a repair never fetches either neighbour. */
export async function keepLayers(todo: Sheet[], signal: AbortSignal, advanced: (n: number) => void) {
  if (!todo.length) return;
  const cache = await caches.open(MAP_TILES);
  const jobs = todo.flatMap(sheet => rangeBatches(sheet.tiles.map(([,off,n]) => [off,n]),sheet.bytes)
    .map(batch => ({sheet,batch})));
  await parallel(jobs, async ({sheet,batch},stop) => {
    const {start,end,pieces} = batch;
    const raw = await readBytes(sheet,start,end-start,stop);
    for (const [offset,n] of pieces) {
      stop.throwIfAborted();
      const part = raw.slice(offset-start,offset-start+n);
      const digest = await sha256(part);
      stop.throwIfAborted();
      // Cache bytes as published. A Content-Encoding header would cause
      // transparent decompression and make the digest ambiguous.
      await cache.put(keyOf(sheet.sha256,offset,n), new Response(part, { headers: {
        'content-type':'application/octet-stream', 'content-length':String(n), 'x-bushline-digest':digest,
      } }));
      advanced(n);
    }
  },signal);
}
