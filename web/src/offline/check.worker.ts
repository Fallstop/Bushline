/// <reference lib="webworker" />
// Keep the render workers free. An explicit map check reads the Cache API,
// decodes one Topo block at a time and never builds a mesh or calls the server.
import init, { worker_init, worker_check } from '../topo/pkg/topo_web.js';
import { packName, rangeKey, SHELL, type Area } from './catalog';
import { discardIfSame, indexBytes } from '../map/packIndex';
import { sha256 as digestOf } from '../lib/api';
import { readKit, RECEIPT } from './kit';
import { keepNetwork, keptNetwork } from './networkFile';
import { HEIGHTS } from './elevation';
import { keyOf, MAP_TILES, payloads } from './layers';

declare const self: DedicatedWorkerGlobalScope;

async function check(area: Area) {
  await init();
  let done = 0, bad = 0, last = 0;
  function advance(size: number) {
    done += size;
    const now = performance.now();
    if (now-last >= 120) {
      self.postMessage({done});
      last = now;
    }
  }
  async function reject(cache: Cache, key: string, rejected?: ArrayBuffer) {
    bad++;
    // Only the unreadable range is released for repair. Other areas remain
    // pinned. The next inventory will also flag any area sharing this tile.
    if (rejected) await discardIfSame(cache,key,new Uint8Array(rejected));
  }
  for (const {pointer, ranges} of area.packs) {
    const cache = await caches.open(packName(pointer.url));
    const key = (start: number, size: number) => rangeKey(pointer.url,start,start+size);
    let head: Uint8Array | undefined;
    // There can be two ranges at offset zero when the first was too short.
    const headers = ranges.filter(([start]) => !start).sort((a,b) => b[1]-a[1]);
    for (const [,size] of headers) {
      const path = key(0,size);
      const buffer = await (await cache.match(path))?.arrayBuffer();
      let ok = buffer?.byteLength === size;
      if (buffer && ok) {
        const bytes = new Uint8Array(buffer);
        if (head) ok = bytes.every((b,i) => head![i] === b);
        else {
          try { head = await indexBytes(pointer,bytes); worker_init(head); }
          catch { ok = false; head = undefined; }
        }
      }
      if (!ok) await reject(cache,path,buffer);
      advance(size);
    }
    for (const [start,size] of ranges) {
      if (start === 0) continue;
      const path = key(start,size);
      const buffer = await (await cache.match(path))?.arrayBuffer();
      if (buffer?.byteLength !== size || (head && !worker_check(new Uint8Array(buffer)))) await reject(cache,path,buffer);
      advance(size);
    }
  }
  if (area.heights?.length) {
    const cache = await caches.open(HEIGHTS);
    for (const {url,bytes,sha256} of area.heights) {
      const hit = await cache.match(url);
      let ok = hit?.status === 204 && !bytes;
      if (hit && !ok) {
        const raw = await hit.arrayBuffer();
        ok = hit.status === 200 && !!bytes && raw.byteLength === bytes && await digestOf(raw) === sha256;
        if (!ok) await reject(cache,url,raw);
      } else if (!hit) bad++;
      advance(bytes);
    }
  }
  if (area.layers?.length) {
    const cache = await caches.open(MAP_TILES);
    for (const sheet of payloads(area.layers)) for (const [,off,n] of sheet.tiles) {
      const path = keyOf(sheet.sha256,off,n);
      const saved = await cache.match(path);
      const raw = await saved?.arrayBuffer();
      if (raw?.byteLength !== n || await digestOf(raw) !== saved?.headers.get('x-bushline-digest'))
        await reject(cache,path,raw);
      advance(n);
    }
  }
  // This is the explicit check. Opening the Library only lists keys, so
  // even a large guide or a seldom-used worker is never read on that path.
  self.postMessage({done,phase:'Checking app and search'});
  const shell = await caches.open(SHELL);
  const files = await readKit(shell);
  if (!files) bad++;
  else for (const path of [RECEIPT,...files]) {
    const r = await shell.match(path);
    if (!r) { bad++; continue; }
    const raw = await r.arrayBuffer();
    const hash = r.headers.get('x-bushline-sha256');
    let ok = raw.byteLength > 0 && await digestOf(raw) === hash;
    if (!hash && (path === RECEIPT || path === '/field-assets.json' || path === '/v1/release' || path.startsWith('/topo/'))) {
      // Receipts created before local pointers carried hashes are still valid.
      try { ok = !!JSON.parse(new TextDecoder().decode(raw)); } catch { ok = false; }
    }
    if (!ok) await reject(shell,path,raw);
  }

  const network = await keptNetwork(true);
  let routing = false;
  if (network) {
    self.postMessage({done,phase:'Checking offline routing'});
    if (network.file.size !== network.bytes || await digestOf(await network.file.arrayBuffer()) !== network.sha256) {
      // The offline lock is held until this worker finishes. Drop only
      // the invalid copy, so the next quote offers the national file again.
      await keepNetwork();
      routing = true;
    }
  }
  self.postMessage({done,bad,routing});
}

self.onmessage = (event: MessageEvent<Area>) => void check(event.data).catch(() => self.postMessage({failed:true}));
