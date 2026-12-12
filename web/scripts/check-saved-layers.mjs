import assert from 'node:assert/strict';

export async function checkSavedLayers({page,context,link,ready,button,click,shot,archiveRanges,offline,mobile,hold}) {
  const uri = new URL(link).origin+'/#map='+(mobile ? 14.5 : 15.1)+'/-41.28509/174.77469';
  const data = () => archiveRanges.filter(r => r.payload);
  const payload = () => data().reduce((sum,r) => sum + r.bytes,0);
  const sw = name => page.getByRole('switch',{name});
  const open = async () => {
    await click('Library');
    await click('Offline maps');
  };
  const name = /Wellington centre/;
  const choose = async () => {
    await open();
    await click('Save this view');
    await button(/^Save ·/).waitFor();
  };
  await page.addInitScript(() => {
    const hits = window.__stored = [];
    const match = CacheStorage.prototype.match;
    CacheStorage.prototype.match = async function (key,...args) {
      const res = await match.call(this,key,...args);
      if (res && typeof key === 'string' && key.startsWith('/_bushline/tile/')) hits.push(key);
      return res;
    };
  });
  await page.goto(uri);
  await ready();
  await choose();
  assert.equal(archiveRanges.length,0);
  await page.getByLabel('Map name').fill('Wellington centre');
  await sw(/Route offline/).click();
  await sw(/Streets & paths/).click();
  await sw(/Streets & paths.*(MB|kB)/).waitFor();
  assert.ok(archiveRanges.length);
  assert.equal(payload(),0);
  await shot('streets-quote');
  await click(/^Save ·/);
  await button('Open map').waitFor();
  const streets = payload();
  assert.ok(streets > 0);
  await click('Add map layers');
  await sw(/Aerial photos/).click();
  await sw(/Aerial photos.*(MB|kB)/).waitFor();
  assert.equal(await sw(/Satellite/).getAttribute('aria-checked'),'true');
  await button(/^Update ·/).waitFor();
  assert.equal(payload(),streets);
  await shot('imagery-quote');
  if (mobile) {
    const marker = archiveRanges.length;
    hold(data().length+6);
    await click(/^Update ·/);
    await page.getByText('Saving map layers').waitFor();
    await page.waitForFunction(async () => (await (await caches.open('bushline-map-tiles-v1')).keys()).length > 54);
    await click('Pause');
    await button(/^Resume ·/).waitFor();
    assert.equal(await page.getByText(/missing or damaged/).count(),0);
    page.once('dialog',d => d.accept());
    await click('Discard added layers');
    await button('Open map').waitFor();
    const original = await inventory();
    assert.equal(original.bytes,streets);
    assert.deepEqual(original.layers,[['osm']]);
    console.log('Interrupted extension rolled back to',original.bytes,'bytes of streets');
    archiveRanges.splice(marker);
    hold(Infinity);
    await click('Add map layers');
    await sw(/Aerial photos/).click();
    await button(/^Update ·/).waitFor();
    hold(data().length+6);
  }
  await click(/^Update ·/);
  if (mobile) {
    await page.getByText('Saving map layers').waitFor();
    await page.waitForFunction(async () => (await (await caches.open('bushline-map-tiles-v1')).keys()).length > 54);
    await click('Pause');
    await button(/^Resume ·/).waitFor();
    await shot('paused');
    hold(Infinity);
    await click(/^Resume ·/);
  }
  await button('Open map').waitFor();
  async function inventory() { return page.evaluate(async () => {
    const receipts = await (await caches.open('bushline-areas-v1')).matchAll();
    const plans = await Promise.all(receipts.map(r => r.json()));
    const store = await caches.open('bushline-map-tiles-v1');
    const keys = await store.keys();
    const sizes = new Map();
    for (const area of plans) {
      if (!area.complete) throw Error('unfinished map');
      for (const p of area.layers) for (const s of p.sheets) for (const [,lo,n] of s.tiles)
        sizes.set('/_bushline/tile/'+s.sha256+'/'+lo+'-'+n,n);
    }
    if (sizes.size !== keys.length) throw Error('unexpected number of stored tiles');
    for (const k of keys) if (!sizes.has(new URL(k.url).pathname)) throw Error('unreferenced tile');
    return {layers:plans.map(a => a.layers.map(p => p.layer)), keys:sizes.size,
      bytes:[...sizes.values()].reduce((s,n) => s+n,0), bounds:plans.at(-1).bounds};
  }); }
  const first = await inventory();
  assert.equal(first.bytes,payload());
  assert.deepEqual(first.layers,[['osm','satellite','aerial']]);
  assert.ok(first.bytes > streets && data().length < first.keys);
  console.log('Wellington',first,'in',data().length,'payload ranges. Index bytes',archiveRanges.filter(r => !r.payload).reduce((s,r) => s+r.bytes,0));
  await shot('extended');
  await click('Check map files');
  await page.getByText('All map files passed the check.').waitFor();
  const tile = await page.evaluate(async () => {
    const cache = await caches.open('bushline-map-tiles-v1');
    const request = (await cache.keys()).at(-1);
    const hit = await cache.match(request);
    const raw = new Uint8Array(await hit.arrayBuffer());
    raw[raw.length >> 1] ^= 1;
    await cache.put(request,new Response(raw,{headers:hit.headers}));
    return raw.length;
  });
  await click('Check map files');
  await button(/^Resume ·/).waitFor();
  const before = data().length;
  await click(/^Resume ·/);
  await button('Open map').waitFor();
  assert.equal(data().length,before+1);
  assert.equal(data().at(-1).bytes,tile);
  assert.deepEqual(await inventory(),first);
  console.log('Repaired just one',tile,'byte payload after a same-length bit flip');
  await click('Open map');
  await ready();

  const browserCache = await context.newCDPSession(page);
  await browserCache.send('Network.clearBrowserCache');
  // Blocking traffic and changing navigator.onLine are independent in Chromium.
  // Exercise both a network outage and the browser's offline/online events.
  async function connection(disconnected) {
    offline(disconnected);
    await context.setOffline(disconnected);
    await browserCache.send('Network.overrideNetworkState',{
      offline: disconnected, latency: 0, downloadThroughput: -1, uploadThroughput: -1,
    });
    await page.waitForFunction(expected => navigator.onLine === expected,!disconnected);
  }
  await connection(true);
  const [w,s,e,n] = first.bounds;
  const centre = [(w+e)/2,(s+n)/2];
  await page.reload();
  await ready();
  await open();
  const saved = page.getByRole('button',{ name });
  await saved.getByText('Saved · Topo, Aerial, Satellite, Streets', { exact:true }).waitFor();
  await shot('saved-area-layers');
  await click(name);
  await click(/Open streets & paths/);
  await page.evaluate(center => window.__map.jumpTo({center,zoom:16.4}),centre);
  await page.waitForFunction(() => {
    const m = window.__map;
    return window.__stored.length && m.isSourceLoaded('vector') &&
      m.queryRenderedFeatures().some(f => f.source === 'vector' && f.sourceLayer === 'roads');
  });
  const roads = await page.evaluate(() => window.__map.queryRenderedFeatures().filter(f => f.source === 'vector' && f.sourceLayer === 'roads').length);
  await shot('saved-streets');
  await open();
  await click(name);
  await page.evaluate(() => window.__stored.length = 0);
  await click(/Open aerial photos/);
  // A fresh load must obtain every visible photo from saved compressed bytes.
  await page.reload();
  await page.waitForFunction(() => !!window.__map);
  await page.evaluate(center => window.__map.jumpTo({center,zoom:17.25}),centre);
  await page.waitForFunction(() => window.__stored.length >= 4 && window.__map.isSourceLoaded('imagery') &&
    window.__map.isSourceLoaded('satellite') && window.__map.loaded());
  const colours = await page.evaluate(() => new Promise(resolve => {
    const map = window.__map;
    map.once('render',() => {
      const gl = map.getCanvas().getContext('webgl2');
      const pixels = new Uint8Array(256*256*4);
      gl.readPixels(gl.drawingBufferWidth/2-128,gl.drawingBufferHeight/2-128,256,256,gl.RGBA,gl.UNSIGNED_BYTE,pixels);
      resolve(new Set(new Uint32Array(pixels.buffer)).size);
    });
    map.triggerRepaint();
  }));
  assert.ok(colours > 2000,'aerial image is empty: '+colours);
  console.log('Offline',roads,'visible road features, aerial patch has',colours,'distinct colours');
  await page.waitForFunction(() => document.querySelector('.credit')?.textContent.includes('Planet'));
  await shot('saved-aerial');
  await click('Map layers');
  await page.waitForFunction(() => {
    const photo = document.querySelector('.basemap .preview img[src^="blob:"]');
    return photo?.complete && !photo.hidden && photo.naturalWidth === 512;
  });
  await page.getByText('Online only',{ exact:true }).waitFor();
  await shot('saved-cards');
  await click('Map key');
  await page.getByText('Marked closed',{exact:true}).waitFor();
  await click('Back');
  await connection(false);
  await page.getByText('Scan',{exact:true}).waitFor();
  await click('Close');
  console.log('PASS offline Layers preview, map key and reconnection');

  // Pin a smaller overlapping area and delete the parent. Every remaining
  // block should still be present, no unique parent block should survive.
  await choose();
  await page.getByLabel('Map name').fill('Wellington detail');
  if (await sw(/Route offline/).count()) await sw(/Route offline/).click();
  await sw(/Streets & paths/).click();
  await sw(/Aerial photos/).click();
  await button(/^Save ·/).waitFor();
  const savedBytes = payload();
  await click(/^Save ·/);
  await button('Open map').waitFor();
  const both = await inventory();
  assert.equal(both.layers.length,2);
  assert.equal(both.bytes-first.bytes,payload()-savedBytes);
  assert.ok(both.bytes < first.bytes*1.3);
  await click('All maps');
  await click(name);
  page.once('dialog',d => d.accept());
  await click('Remove offline map');
  await button(/Wellington detail/).waitFor();
  const second = await inventory();
  assert.equal(second.layers.length,1);
  assert.ok(second.keys < first.keys);
  await click(/Wellington detail/);
  await click('Check map files');
  await page.getByText('All map files passed the check.').waitFor();
  console.log('Nested area reused',second.bytes-(both.bytes-first.bytes),'of',second.bytes,'bytes, passed after parent removal');
  page.once('dialog',d => d.accept());
  await click('Remove offline map');
  await page.waitForFunction(async () => !await caches.has('bushline-map-tiles-v1'));
}
