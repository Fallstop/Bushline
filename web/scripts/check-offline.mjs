import { measureSearch } from './measure-search.mjs';
import { checkDrawing } from './check-draw.mjs';
import { zstdFiles } from './dataset-files.mjs';
// Browser integration test. Service worker registration bypasses Playwright request routes,
// so use a short-lived, loopback-only fixture and cut the network before the second launch.
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { createHash } from 'node:crypto';
import { chromium } from 'playwright-core';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { homedir } from 'node:os';
import { open, mkdir, readFile } from 'node:fs/promises';
import { resolve, extname, join, sep, basename } from 'node:path';
import { fileURLToPath } from 'node:url';

const dist = process.env.BUSHLINE_TEST_DIST ? resolve(process.env.BUSHLINE_TEST_DIST) : fileURLToPath(new URL('../dist/', import.meta.url));
const local = process.env.BUSHLINE_MAP_DATA ?? join(homedir(), '.local/share/bushline');
const tiles = join(local, 'tiles'), packs = join(local,'topo-packs');
const mime = { '.html':'text/html', '.txt':'text/plain', '.js':'text/javascript', '.wasm':'application/wasm', '.json':'application/json',
  '.png':'image/png','.svg':'image/svg+xml','.webmanifest':'application/manifest+json','.woff2':'font/woff2','.css':'text/css' };
let outage;
const immutable = 'public, max-age=31536000, immutable';
let disabled = false, wholeNetworks = 0, downloaded = 0;
const errors = [];
const run = promisify(execFile);
const python = process.env.BUSHLINE_TEST_PYTHON;
const oneTile = fileURLToPath(new URL('../../tooling/maps/release_tile.py',import.meta.url));
const mobile = process.argv.includes('--mobile');
const archiveRanges = [];
let holdAfter = Infinity;
let heightHeads = 0, heightBytes = 0;
const samples = new Map(), fetched = new Map();
const zstd = await zstdFiles(tiles);
/** The site it serves, and whether its tile server has the datasets as zstd. */
const serving = { dist, zstd: true };
const fixture = createServer(async (req,res) => {
  if (disabled) { res.destroy(); return; }
  try {
    const path = decodeURIComponent(new URL(req.url,'http://localhost').pathname);
    if (req.method !== 'HEAD') fetched.set(path,(fetched.get(path) ?? 0)+1);
    if (outage) {
      if (/^\/(assets\/|v1\/(o|r)\/)/.test(path) && !path.includes('/t/') && !path.endsWith('.avif')) outage.network.push(path);
      if (path === '/' || path === '/v1/release' || path.startsWith('/topo/') && path.endsWith('.json')) {
        if (outage.stall) { outage.blocked.add(res); return; }
        res.writeHead(path === '/' ? 503 : 200, { 'content-type': 'text/html' });
        res.end('<h1>No upstream connection</h1>');
        return;
      }
    }
    if (path.endsWith('.geojson.zst')) {
      const body = serving.zstd ? await zstd.body(path) : undefined;
      res.writeHead(body ? 200 : 404, body ? { 'content-type':'application/zstd', 'content-length':body.length, 'cache-control':immutable } : {});
      res.end(req.method === 'HEAD' ? undefined : body);
      return;
    }
    let file;
    if (path.startsWith('/topo/')) file = join(packs,basename(path));
    else if (path === '/v1/release') file = join(tiles,'current.json');
    else if (path.startsWith('/v1/live/')) file = join(tiles,'live',basename(path));
    else if (python && path.includes('/t/elevation/')) {
      const [, , , release, , layer, z, x, y] = path.split('/');
      if (!samples.has(path)) samples.set(path,run(python,[oneTile,tiles,release,layer,z,x,y],{ encoding:'buffer', maxBuffer:2097152 }));
      const { stdout } = await samples.get(path);
      if (req.method === 'HEAD') heightHeads++;
      else heightBytes += stdout.length;
      if (!stdout.length) { res.writeHead(204); res.end(); return; }
      const etag = '"sha256-' + createHash('sha256').update(stdout).digest('hex') + '"';
      res.writeHead(200,{ 'content-type':'image/webp','content-length':stdout.length,'cache-control':'no-store',etag });
      res.end(req.method === 'HEAD' ? undefined : stdout);
      return;
    }
    else if (path.includes('/t/')) { res.writeHead(204); res.end(); return; }
    else if (path.startsWith('/v1/r/')) {
      file = resolve(tiles,'releases',path.slice(6));
      assert.ok(file.startsWith(tiles+sep));
    }
    else if (path.startsWith('/v1/o/')) file = join(tiles,path.endsWith('.avif') ? 'media-objects' : path.endsWith('.pmtiles') ? 'objects' : 'dataset-objects',basename(path));
    else {
      file = resolve(serving.dist,path === '/' ? 'index.html' : path.slice(1));
      assert.ok(file.startsWith(serving.dist));
    }
    const suffix = extname(file);
    res.setHeader('content-type',mime[suffix] || 'application/octet-stream');
    res.setHeader('cache-control',path.endsWith('.geojson.gz') ? immutable : 'no-store');
    if (suffix === '.pmtiles') {
      const etag = '"sha256-'+basename(path,'.pmtiles')+'"';
      assert.equal(req.headers['if-match'],etag);
      assert.ok(req.headers.range,'test must never request an entire cell');
      res.setHeader('etag',etag);
    }
    if (req.headers.range) {
      const [,lo,hi] = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range);
      const fd = await open(file);
      try {
        const { size } = await fd.stat(), start = +lo, end = Math.min(+hi+1,size);
        assert.ok(end > start && end-start <= 16*1024*1024);
        const data = Buffer.alloc(end-start);
        await fd.read(data,0,data.length,start);
        res.writeHead(206, { 'content-range': `bytes ${start}-${end-1}/${size}`, 'content-length': data.length });
        if (suffix === '.pmtiles') {
          const h = Buffer.alloc(127);
          await fd.read(h,0,127,0);
          const base = Number(h.readBigUInt64LE(56));
          assert.ok(start >= base || end <= base);
          if (start >= base && archiveRanges.filter(r => r.payload).length >= holdAfter) return;
          archiveRanges.push({payload:start >= base, start, bytes:data.length});
        } else downloaded += data.length;
        res.end(data);
      } finally { await fd.close(); }
      return;
    }
    assert.notEqual(suffix,'.tpk','test must never request the whole Topo pack');
    if (suffix === '.tnk') wholeNetworks++;
    const data = await readFile(file);
    res.writeHead(200,{ 'content-length': data.length });
    res.end(data);
  } catch (e) {
    if (e.code !== 'ENOENT') errors.push(String(e));
    res.writeHead(404); res.end();
  }
});

const browser = await chromium.launch({ executablePath: process.env.CHROME_BIN,
  args: process.env.BUSHLINE_VULKAN ? ['--use-angle=vulkan','--enable-gpu','--ignore-gpu-blocklist']
    : ['--enable-unsafe-swiftshader','--use-angle=swiftshader','--ignore-gpu-blocklist'] });
/** Another visitor's browser. */
async function visitor() {
  const context = await browser.newContext({ viewport: mobile ? {width:390,height:844} : { width: 1180, height: 790 },
    hasTouch:mobile, isMobile:mobile, reducedMotion: 'reduce' });
  await context.addInitScript(() => {
    window.__topoStatus = { push: (s) => { window.__lastTopo = s; } };
  });
  return context;
}
const context = await visitor();
const out = process.env.BUSHLINE_SHOTS;
if (out) await mkdir(out, { recursive:true });
let page;
function watch(p) {
  p.setDefaultTimeout(24000);
  p.on('pageerror',(e) => errors.push(e.message));
  if (process.env.VERBOSE) p.on('console',(m) => {
    if (m.type() === 'info' || m.type() === 'error') console.log(m.type(),m.text().slice(0,105));
  });
}
const button = (name) => page.getByRole('button',{ name,exact:typeof name === 'string' });
const shot = (name) => out && page.screenshot({ path: join(out,(mobile ? 'm-' : '')+'offline-'+name+'.png') });
const click = (name) => mobile ? button(name).tap() : button(name).click();
const ready = () => page.waitForFunction(() => window.__lastTopo?.tiles?.shown > 0);

async function runScenario() {
  fixture.listen(0,'127.0.0.1');
  await once(fixture,'listening');
  const link = 'http://127.0.0.1:' + fixture.address().port + (python ? '/#map=11.8/-38.655/176.07' : '/#map=13.6/-38.684/176.07');
  page = await context.newPage();
  watch(page);
  if (process.argv.includes('--basemaps')) {
    const { checkSavedLayers } = await import('./check-saved-layers.mjs');
    await checkSavedLayers({page,context,link,ready,button,click,shot,archiveRanges,offline:on => disabled = on,mobile,hold:n => holdAfter=n});
    assert.deepEqual(errors,[]);
    return;
  }
  if (process.argv.includes('--datasets')) {
    const { checkDatasets } = await import('./check-datasets.mjs');
    await checkDatasets({ visitor, link, mobile, serving, fetched, watch, offline:on => disabled = on });
    assert.deepEqual(errors,[]);
    return;
  }
  if (process.argv.includes('--topo-bench')) {
    const { measureTopo } = await import('./measure-topo.mjs');
    return measureTopo(page,link,Number(process.env.REPEATS ?? 24));
  }
  if (process.argv.includes('--doc-bench')) {
    const { measureDoc } = await import('./measure-doc.mjs');
    return measureDoc(page, link, Number(process.env.REPEATS ?? 5), out);
  }
  await page.goto(link);
  await ready();
  if (process.argv.includes('--search-bench')) console.log('renderer', await page.evaluate(() => {
    const gl = window.__map.getCanvas().getContext('webgl2');
    const debug = gl.getExtension('WEBGL_debug_renderer_info');
    return debug ? gl.getParameter(debug.UNMASKED_RENDERER_WEBGL) : 'unknown';
  }));
  await click('Library');
  if (!process.argv.includes('--search-bench')) {
    // Exercise both browser decisions without depending on engagement or profile settings.
    await page.evaluate(() => {
      let requests = 0;
      window.storageRequests = () => requests;
      const api = navigator.storage;
      api.persisted = async () => requests > 1;
      api.persist = async () => ++requests > 1;
    });
    await click('Offline maps');
    await button('Request persistent storage').waitFor();
    assert.equal(await page.evaluate(() => window.storageRequests()),0);
    await click('Request persistent storage');
    await page.getByText(/Persistent storage wasn’t granted/).waitFor();
    await click('Back');
    await click('Offline maps');
    await click('Request persistent storage');
    await page.getByText(/Persistent storage is on/).waitFor();
    await click('Back');
    await click('Offline maps');
    await page.getByText(/Persistent storage is on/).waitFor();
    assert.equal(await page.evaluate(() => window.storageRequests()),2);
    console.log('PASS storage requested only on tap, declined, granted and remembered');
    await click('Back');
  }
  await click('Offline maps');
  await click('Save this view');
  await button(/^Save ·/).waitFor();
  await page.getByLabel('Map name').fill('Taupō lakefront');
  if (python) {
    assert.equal(heightHeads,0);
    await page.getByRole('switch',{name:/Elevation profiles/}).click();
    await page.getByRole('switch',{name:/Elevation profiles.*(kB|MB)/}).waitFor();
    assert.ok(heightHeads > 0 && heightHeads <= 96);
    assert.equal(heightBytes,0);
    console.log('profiles',heightHeads,'tiles');
  }
  console.log('quote', await button(/^Save ·/).innerText());
  await shot('estimate');
  await click(/^Save ·/);
  await button('Open map').waitFor();
  assert.equal(wholeNetworks,1);
  const initial = await page.evaluate(async () => {
    const records = await (await caches.open('bushline-areas-v1')).matchAll();
    const a = await records[0].json();
    const count = (await (await caches.open('bushline-field-v1')).keys()).length;
    const heights = a.heights?.reduce((n,t) => n+t.bytes,0);
    return { count, heights, complete:a.complete, tiles:a.packs.map((p) => p.ranges.length), bytes:a.bytes };
  });
  console.log({ initial, downloaded });
  assert.ok(initial.count > 30 && initial.complete && initial.tiles.every((n)=>n>1));
  if (python) assert.ok(initial.heights > 0 && initial.heights === heightBytes);
  await shot('saved');
  if (process.argv.includes('--search-bench')) return measureSearch(page,link,Number(process.env.REPEATS ?? 5));
  const browserCache = await context.newCDPSession(page);
  // The phone may be connected to a hotspot with no route to the tile service.
  // Stop the HTTP requests at the origin, leaving navigator.onLine true.
  for (const stall of [false,true]) {
    await browserCache.send('Network.clearBrowserCache');
    await page.goto('about:blank');
    outage = { blocked:new Set(), network:[], stall };
    try {
      await page.goto(link,{waitUntil:'domcontentloaded',timeout:11000});
      await ready();
      const search = page.getByLabel('Search places, DOC tracks, huts and campsites');
      await search.fill('Taupo');
      await page.getByText('Taupō',{ exact:true }).first().waitFor();
      assert.equal(await page.evaluate(() => navigator.onLine),true);
      if (stall) assert.ok(outage.blocked.size >= 2);
      assert.deepEqual(outage.network,[]);
      console.log('PASS pinned app and search',stall ? 'stalled requests' : 'server error and HTML returned for JSON', outage.blocked.size);
    } finally {
      for (const res of outage.blocked) res.destroy();
      outage = undefined;
    }
  }
  await page.goto('about:blank');
  await page.goto(link);
  await ready();
  await click('Library');
  await click('Offline maps');
  await click(/Taupō lakefront/);
  await button('Open map').waitFor();
  // Simulate partial cache eviction. Resume should fetch exactly the missing bytes and
  // should never download another copy of the national routing file.
  const evicted = await page.evaluate(async () => {
    const c = await caches.open('bushline-areas-v1');
    const record = await (await c.matchAll())[0].json();
    const {pointer,ranges} = record.packs[1];
    const tiles = await caches.open('bushline-pack-'+pointer.url.split('/').pop());
    const [lo,n] = ranges.at(-1);
    if (!await tiles.delete(pointer.url+'?bytes='+lo+'-'+(lo+n-1))) throw Error('Missing fixture tile');
    return n;
  });
  await click('All maps');
  await page.getByText('Incomplete · Resume').waitFor();
  await click(/Taupō lakefront/);
  await button(/^Resume ·/).waitFor();
  console.log('resume',evicted,await button(/^Resume ·/).innerText());
  const before = downloaded;
  await click(/^Resume ·/);
  await button('Open map').waitFor();
  assert.equal(wholeNetworks,1);
  assert.equal(downloaded-before,evicted);
  if (python) {
    const removed = await page.evaluate(async () => {
      const c = await caches.open('bushline-areas-v1');
      const record = await (await c.matchAll())[0].json();
      const tile = record.heights.find(t => t.bytes > 0);
      if (!await (await caches.open('bushline-elevation-v1')).delete(tile.url)) throw Error('No terrain tile');
      return tile.bytes;
    });
    const was = heightBytes;
    await click('All maps');
    await page.getByText('Incomplete · Resume').waitFor();
    await click(/Taupō lakefront/);
    await click(/^Resume ·/);
    await button('Open map').waitFor();
    assert.equal(heightBytes - was, removed);
    assert.equal(downloaded-before,evicted);
    console.log('repaired one height tile',removed);
  }
  // A missing app worker is also incomplete even if every tile is present.
  const lost = await page.evaluate(async () => {
    const shell = await caches.open('bushline-field-v1');
    const key = (await shell.keys()).find((key) => key.url.includes('routing.worker-'));
    if (!key || !await shell.delete(key)) throw Error('Missing worker fixture');
    return new URL(key.url).pathname;
  });
  await click('All maps');
  await page.getByText('Incomplete · Resume').waitFor();
  await click(/Taupō lakefront/);
  await click(/^Resume ·/);
  await button('Open map').waitFor();
  assert.equal(wholeNetworks, 1);
  assert.equal(downloaded-before,evicted);
  assert.ok(await page.evaluate(async (k) => !!await caches.match(k, { cacheName: 'bushline-field-v1' }), lost));
  console.log('restored missing route worker without another tile or national routing copy');
  await context.setOffline(true);
  await click('Check map files');
  await page.getByText('All map files passed the check.').waitFor();
  await context.setOffline(false);
  const damage = await page.evaluate(async () => {
    const area = await (await (await caches.open('bushline-areas-v1')).matchAll())[0].json();
    const {pointer,ranges} = area.packs[1];
    const pack = await caches.open('bushline-pack-'+pointer.url.split('/').pop());
    const [lo,n] = ranges.at(-1);
    // A same-length bad body survives a normal fast inventory.
    await pack.put(pointer.url+'?bytes='+lo+'-'+(lo+n-1),new Response(new Uint8Array(n)));
    const height = area.heights?.find(t => t.bytes > 0);
    if (height) await (await caches.open('bushline-elevation-v1')).put(height.url,new Response(new Uint8Array(height.bytes)));
    // A different pack keeps all its tiles but has lost a valid directory.
    const primary = area.packs[0], url = primary.pointer.url;
    if (!primary.pointer.headSha256) throw Error('Saved directory has no local digest');
    const top = await caches.open('bushline-pack-'+url.split('/').pop());
    const index = Math.max(...primary.ranges.filter(([at])=>!at).map(([,size])=>size));
    const key = url+'?bytes=0-'+(index-1);
    const bytes = new Uint8Array(await (await top.match(key)).arrayBuffer());
    bytes[15] ^= 1;  // valid index layout, different grid origin
    await top.put(key,new Response(bytes));
    return {topo:n,height:height?.bytes ?? 0,index};
  });
  const oldTopo = downloaded, oldHeight = heightBytes;
  await click('Check map files');
  await page.getByText(/Some map files are missing or damaged/).waitFor();
  await button(/^Resume ·/).waitFor();
  await shot('broken-tiles');
  await click(/^Resume ·/);
  await button('Open map').waitFor();
  await click('Check map files');
  await page.getByText('All map files passed the check.').waitFor();
  assert.equal(downloaded - oldTopo, damage.topo + damage.index);
  assert.equal(heightBytes - oldHeight, damage.height);
  assert.equal(wholeNetworks, 1);
  console.log('PASS offline check and repair of same-length corruption',damage);
  const broken = await page.evaluate(async () => {
    const cache = await caches.open('bushline-field-v1');
    const keys = (await cache.keys()).map(k => new URL(k.url).pathname);
    const targets = [
      keys.find(p => p.startsWith('/v1/o/') && p.endsWith('.zst')),
      keys.find(p => p.startsWith('/assets/') && p.endsWith('.pbf')),
    ];
    for (const path of targets) {
      if (!path) throw Error('no saved search or country files');
      const r = await cache.match(path);
      const data = new Uint8Array(await r.arrayBuffer());
      data[data.length >> 1] ^= 1;
      await cache.put(path,new Response(data,{ headers:r.headers }));
    }
    // Keep the original file length and metadata. A key inventory alone
    // cannot detect a bit flip in a Blob.
    await new Promise((resolve,reject) => {
      const op = indexedDB.open('bushline-network',1);
      op.onerror = () => reject(op.error);
      op.onsuccess = () => {
        const db = op.result;
        const tx = db.transaction('keep','readwrite'), store = tx.objectStore('keep');
        tx.onabort = () => reject(tx.error);
        const read = store.get('active');
        read.onsuccess = () => {
          const value = read.result;
          store.put({ ...value, file:new Blob([new Uint8Array([0,0,0,0]),value.file.slice(4)]) },'active');
        };
        tx.oncomplete = () => { db.close(); resolve(); };
      };
    });
    return targets;
  });
  const beforeRepair = new Map(fetched), beforeRanges = downloaded;
  await click('Check map files');
  await page.getByText(/Offline routing also needs/).waitFor();
  await button(/^Resume ·/).waitFor();
  assert.equal(await page.getByRole('switch',{name:/Route offline/}).getAttribute('aria-checked'),'true');
  await click(/^Resume ·/);
  await button('Open map').waitFor();
  await click('Check map files');
  await page.getByText('All map files passed the check.').waitFor();
  assert.equal(downloaded,beforeRanges);
  assert.equal(wholeNetworks,2);
  for (const path of broken) assert.equal(fetched.get(path) - beforeRepair.get(path),1,path);
  console.log('PASS repaired damaged search, app and routing bytes with zero further Topo requests');
  // A route-shaped map and its surrounding rectangle should reuse the same
  // byte ranges even when the smaller map was saved first.
  async function aroundMilford(preview = false) {
    await page.goto(link);
    await page.reload();
    await ready();
    const started = Date.now();
    await page.getByLabel('Search places, DOC tracks, huts and campsites').fill('Milford Track');
    await button(/Milford Track.*Walk/i).first().click();
    console.log('DOC search on reload',Date.now()-started,'ms');
    if (preview) {
      const stop = /Clinton Hut.*Piece 1.*away/;
      await button(stop).waitFor();
      await button(/Mintaro Hut.*Piece 1/).waitFor();
      await button(/Dumpling Hut.*Piece 2/).waitFor();
      await button(stop).scrollIntoViewIfNeeded();
      await shot('doc-stops');
      await click(stop);
      await page.getByText('Clinton Hut',{ exact:true }).first().waitFor();
      await click('Back');
      await button(stop).waitFor();
      await click('Save route');
      await button(/View DOC guide.*4 days/).waitFor();
      await button(stop).waitFor();
      await shot('doc-saved');
      await click(/View DOC guide/);
      await button('Saved').waitFor();
      await click('Follow');
      await button('Start following').waitFor();
      await button('Show my location').waitFor();
      await page.waitForFunction(() => !window.__map.isMoving() && window.__map.getSource('trip-nodes'));
      await page.waitForTimeout(350);
      await shot('doc-preview');
      await click('Back');
    }
    await click('Save offline map');
    await button('Around route').waitFor();
    assert.equal(await button('Around route').getAttribute('aria-pressed'),'true');
  }
  await aroundMilford(true);
  await button(/^Save ·/).waitFor();
  const labelOf = async () => (await button(/^Save ·/).innerText()).trim();
  const narrow = await labelOf();
  await page.getByLabel('Map name').fill('Milford pack');
  await shot('outline');
  await click('Rectangle');
  const wide = await labelOf();
  assert.ok(parseFloat(wide.split('·')[1]) > parseFloat(narrow.split('·')[1]));
  await shot('wide');
  await click('Around route');
  assert.equal(await labelOf(),narrow);
  assert.equal(await page.getByLabel('Map name').inputValue(),'Milford pack');
  await click(/^Save ·/);
  await button('Open map').waitFor();
  await aroundMilford();
  await button('Open map').waitFor();
  await click('Rectangle');
  const extra = await labelOf();
  await page.getByLabel('Map name').fill('Milford box');
  await click(/^Save ·/);
  await button('Open map').waitFor();
  const maps = await page.evaluate(async () => {
    const cache = await caches.open('bushline-areas-v1');
    return Promise.all((await cache.matchAll()).map(async (r) => {
      const { name, outline, bytes } = await r.json();
      return { name, corners:outline?.length, bytes };
    }));
  });
  const route = maps.find((r) => r.name === 'Milford pack');
  assert.ok(route.corners > 5 && route.corners <= 324);
  assert.ok(maps.find((r) => r.name === 'Milford box').bytes > route.bytes);
  assert.equal(wholeNetworks,2);
  page.once('dialog',(d) => d.accept());
  await click('Remove offline map');
  await click(/Milford pack/);
  await button('Open map').waitFor();
  console.log('PASS overlapping route + rectangle', { narrow, wide, extra, maps });
  // Preview, refine and save a user-drawn area outside both previous maps.
  await page.goto(link.slice(0,link.indexOf('#')) + '#map=11.2/-41.291/174.772');
  await page.reload();
  await ready();
  await checkDrawing({page,click,btn:button,shot,mobile});
  await click('Check size');
  await button(/^Save ·/).waitFor();
  await button('Your outline').waitFor();
  await click('Back');
  await button('Corner 5').waitFor();
  assert.equal(await button('Undo').isEnabled(),true);
  await click('Check size');
  const chosen = await labelOf();
  await click('Rectangle');
  const wider = await labelOf();
  assert.ok(parseFloat(wider.split('·')[1]) >= parseFloat(chosen.split('·')[1]));
  await click('Your outline');
  assert.equal(await labelOf(),chosen);
  await page.getByLabel('Map name').fill('Harbour');
  await shot('custom-quote');
  await click(/^Save ·/);
  await button('Open map').waitFor();
  const length = await page.evaluate(async () => {
    const cache = await caches.open('bushline-areas-v1');
    for (const r of await cache.matchAll()) {
      const a = await r.json();
      if (a.name === 'Harbour' && a.complete) return a.outline?.length;
    }
  });
  assert.equal(length,5);
  assert.equal(wholeNetworks,2);
  console.log('PASS hand-drawn area and preserved edit history', { length, chosen, wider });
  // Delete only browser HTTP cache, leaving the explicit user pins, then navigate from a
  // fresh tab. No pre-existing worker, map instance or live HTTP response can draw this view.
  await page.evaluate(() => navigator.serviceWorker.ready.then(() => true));
  const cdp = await context.newCDPSession(page);
  await cdp.send('Network.clearBrowserCache');
  await page.close();
  disabled = true;
  await context.setOffline(true);
  page = await context.newPage();
  watch(page);
  await page.goto(link);
  await ready();
  await shot('cold');
  const search = page.getByLabel('Search places, DOC tracks, huts and campsites');
  await search.fill('Taupo');
  await page.getByText('Taupō',{ exact:true }).first().waitFor();
  await search.press('Escape');
  await click('Plan a route');
  for (const q of ['-38.6239, 176.0691','-38.685, 176.07032']) {
    await click('Find a point');
    const field = page.getByLabel('Search for a route point');
    await field.fill(q);
    await field.press('Enter');
  }
  await page.waitForFunction(() => document.querySelector('button.save-plan')?.disabled === false);
  const label = await page.locator('.plan-head h1').innerText();
  assert.equal(label,'9.22 km');
  assert.equal(await page.locator('.retry-route').count(),0);
  console.log('cold offline route',label);
  await shot('route');
  if (python) {
    await click('Show elevation');
    const profile = page.locator('.profile-values');
    await profile.waitFor();
    const climb = await profile.innerText();
    console.log('offline profile',climb.replaceAll('\n',' '));
    assert.match(climb,/84 m/);
    assert.match(climb,/127 m/);
    await page.getByLabel('Explore elevation along route').focus();
    await page.keyboard.press('ArrowRight');
    await page.locator('.height-pin').waitFor();
    await shot('heights');
    await click('Elevation');
  }
  await click('Close and keep draft');
  await click('Library');
  await click('Offline maps');
  await click(/Taupō lakefront/);
  await click('Open map');
  await ready();
  if (await button('Close').count()) await button('Close').first().click();
  const icons = await page.evaluate(async () => {
    const manifest = await (await fetch('/manifest.webmanifest')).json();
    return Promise.all(manifest.icons.filter(i => i.type === 'image/png').map(async item => {
      const response = await fetch(item.src);
      const bitmap = await createImageBitmap(await response.blob());
      const size = bitmap.width + 'x' + bitmap.height;
      bitmap.close();
      return [item.sizes, size, response.headers.get('content-type')];
    }));
  });
  assert.deepEqual(icons,[['192x192','192x192','image/png'],['512x512','512x512','image/png']]);
  const notices = await context.newPage();
  const response = await notices.goto(new URL('/licences/bundled.txt',page.url()).href);
  assert.equal(response.status(),200);
  assert.match(response.headers()['content-type'],/^text\/plain/);
  const body = await notices.locator('body').innerText();
  for (const name of ['Noto Sans','Roboto Condensed','Roboto Mono','MapLibre GL JS','Zustand']) assert.ok(body.includes(name));
  await notices.close();
  console.log('PASS offline app manifest, icons and licence navigation');
  const pinned = await page.evaluate(async () => {
    const files = await (await fetch('/field-assets.json')).json();
    return files.filter(f => /^\/assets\/[^/]+\.pbf$/.test(f.url));
  });
  assert.equal(pinned.length, 8);
  for (const zoom of [3.4,4.4,5.1]) {
    await page.evaluate(zoom => window.__map.jumpTo({zoom, center:[173,-41], bearing:0}), zoom);
    await page.waitForFunction(z => {
      const m = window.__map;
      if (Math.abs(m.getZoom()-z) > .01 || !m.isSourceLoaded('vector') || !m.querySourceFeatures('vector', {sourceLayer: 'earth'}).length) return false;
      return m.querySourceFeatures('vector', {sourceLayer: 'places'}).some(f => f.properties.name === 'Wellington');
    }, zoom);
    await shot('country-' + Math.floor(zoom));
  }
  assert.deepEqual(errors,[]);
  console.log('PASS offline cold start, Topo, search, routes, map reopening and country overview');
}

try {
  await runScenario();
} catch (e) {
  if (!page.isClosed()) {
    await shot('error');
    console.error((await page.locator('body').innerText()).slice(0,600));
    console.error(await page.evaluate(() => [window.__lastTopo?.state,window.__lastTopo?.tiles]));
  }
  console.error(errors.slice(0,12));
  throw e;
} finally {
  await browser.close();
  fixture.closeAllConnections();
  fixture.close();
}
