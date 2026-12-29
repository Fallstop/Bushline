import assert from 'node:assert/strict';

/** Inject failures into the local pack requests and check an actual context
 * restoration. All attempts share one map and one in-progress route. */
export async function checkRecovery({page,link,click,btn,shot,add}) {
  await page.addInitScript(() => {
    window.__topoStatus = [];
    window.activeTiles = new Set();
    const asked = new Set();
    window.Worker = class extends Worker {
      constructor(url,opts) {
        const broken = String(url).includes('topo.worker') && window.breakWorker && !--window.breakWorker;
        super(broken ? 'data:text/javascript,throw Error("Test")' : url,opts);
        if (String(url).includes('topo.worker')) window.activeTiles.add(this);
      }
      postMessage(msg,...rest) {
        // Delay requests from an overview the map will leave before its workers reply. Those for
        // tiles asked for before are answered from the browser's cache, even offline.
        const overview = msg?.url?.includes('topo250-');
        const fresh = overview && !asked.has(String(msg.key));
        if (overview) asked.add(String(msg.key));
        if (window.parkOverview && overview) {
          window.parkedFresh ||= fresh;
          window.parkOverview.push(() => new Promise(resolve => {
            const replied = e => {
              if (String(e.data.key) !== String(msg.key)) return;
              this.removeEventListener('message',replied);
              resolve(!!e.data.error);
            };
            this.addEventListener('message',replied);
            super.postMessage(msg,...rest);
          }));
          return;
        }
        super.postMessage(msg,...rest);
      }
      terminate() {
        window.activeTiles.delete(this);
        super.terminate();
      }
    };
  });
  let badPointer = true, cut = false;
  const refused = new Set(), served = new Map();
  let indexLoads = 0;
  await page.route('**/topo/current.json',route => badPointer ?
    route.fulfill({status:200,json:{url:'incomplete'}}) : route.fallback());
  // The byte count is plausible, but neither decoder can read this response.
  function damage(route) {
    const [,start,end] = /^bytes=(\d+)-(\d+)$/.exec(route.request().headers().range);
    return route.fulfill({status:206,headers:{'content-range':`bytes ${start}-${end}/*`},
      body:Buffer.alloc(Number(end)-Number(start)+1)});
  }
  let badRoads = true, damaged = 0;
  await page.route('**/topo/*.tnk',route => {
    if (!badRoads || route.request().headers().range.startsWith('bytes=0-')) return route.fallback();
    damaged++;
    return damage(route);
  });
  await page.route('**/topo/*.tpk',route => {
    const r = route.request();
    if (!r.url().includes('topo50-')) return route.fallback();
    if (r.headers().range.startsWith('bytes=0-')) {
      indexLoads++;
      return route.fallback();
    }
    const key = r.headers().range;
    if (cut) {
      refused.add(key);
      return damage(route);
    }
    served.set(key,(served.get(key) ?? 0)+1);
    return route.fallback();
  });
  const drawn = async () => {
    await page.waitForFunction(() => {
      const last = window.__topoStatus.at(-1);
      return last?.state === 'drawing' && last.tiles.shown > 0 && !last.tiles.unavailable && window.__map?.getLayer('topo-vector');
    },undefined,{timeout:35000});
    await btn('Retry Topo').waitFor({state:'detached'});
  };
  await page.goto(link);
  await btn('Retry Topo').waitFor();
  await page.evaluate(() => { window.firstMap = window.__map; });
  badPointer = false;
  await page.evaluate(() => { window.breakWorker = 2; });
  await click('Retry Topo');
  await page.waitForFunction(() => window.__topoStatus.at(-1)?.reason === 'A Topo tile worker stopped');
  await click('Retry Topo');
  await drawn();
  console.log('PASS Topo retry after interrupted startup, and after one worker of several did not start');
  await click('Plan a route');
  await btn('Find a point').waitFor();
  await add('-38.6239, 176.0691');
  await add('-38.685, 176.07032');
  await btn('Network unavailable · Retry routing').waitFor();
  assert.ok(damaged);
  badRoads = false;
  await click('Network unavailable · Retry routing');
  await page.waitForFunction(() => window.__map.getSource('trip-path') && !document.querySelector('button.save-plan')?.disabled);
  assert.equal(await btn('Network unavailable · Retry routing').count(),0);
  assert.match(await page.locator('.plan-head h1').innerText(),/km$/);
  console.log('PASS damaged routing blocks replaced on retry');
  const original = await page.evaluate(() => window.__map.getSource('trip-path').getData());
  assert.ok(original.features.length > 0);
  // Move far enough that no previously cached tile covers the new view.
  cut = true;
  await page.evaluate(() => window.__map.jumpTo({center:[174.785,-41.286],zoom:13.4}));
  await btn('Retry Topo').waitFor();
  assert.ok(refused.size);
  const before = await page.evaluate(() => {
    window.firstWorker = [...window.activeTiles][0];
    return window.__topoStatus.at(-1).tiles;
  });
  assert.ok(before.unavailable > 0);
  await page.waitForFunction(() => {
    const m = window.__map;
    return m.isSourceLoaded('vector') && m.queryRenderedFeatures().some(f => f.source === 'vector');
  },undefined,{timeout:25000});
  await shot('missing-tiles');
  cut = false;
  await click('Retry Topo');
  await drawn();
  assert.ok([...refused].some(key => served.has(key)));
  assert.ok(await page.evaluate(() => window.activeTiles.has(window.firstWorker)));
  console.log('PASS visible range failures reported and retried with the existing workers');
  await page.evaluate(() => {
    window.firstWorker.dispatchEvent(new ErrorEvent('error',{message:'Test interruption',cancelable:true}));
  });
  await btn('Retry Topo').waitFor();
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await drawn();
  assert.ok(await page.evaluate(() => !window.activeTiles.has(window.firstWorker)));
  console.log('PASS renderer worker recovery on reconnect');
  // The magic and length still match. A cached directory from a legacy
  // publisher must also survive an actual decode before the layer can use it.
  const priorCount = indexLoads;
  await page.evaluate(async () => {
    const name = (await caches.keys()).find(name => name.startsWith('bushline-pack-') && name.includes('topo50-'));
    const cache = await caches.open(name);
    const path = (await cache.keys()).find(r => r.url.includes('?bytes=0-'));
    const bytes = new Uint8Array(await (await cache.match(path)).arrayBuffer());
    bytes[12] = 255;
    await cache.put(path,new Response(bytes));
    window.__topoStatus.length = 0;
    [...window.activeTiles][0].dispatchEvent(new ErrorEvent('error',{message:'Test restart',cancelable:true}));
  });
  await btn('Retry Topo').waitFor();
  await page.evaluate(() => { window.__topoStatus.length = 0; });
  await click('Retry Topo');
  await page.waitForFunction(() => window.__topoStatus.some(s => s?.state === 'failed'));
  await click('Retry Topo');
  await drawn();
  assert.equal(indexLoads,priorCount+1);
  assert.deepEqual(await page.evaluate(() => window.__map.getSource('trip-path').getData()),original);
  console.log('PASS unusable saved index evicted and fetched once');
  await page.evaluate(() => {
    const m = window.__map;
    window.prior = [...window.activeTiles];
    window.__topoStatus.length = 0;
    const loss = m.getCanvas().getContext('webgl2').getExtension('WEBGL_lose_context');
    // The browser allows restoration after dispatching the entire loss event.
    m.once('webglcontextlost', () => setTimeout(() => loss.restoreContext(), 80));
    m.once('webglcontextrestored', () => { window.restored = true; });
    loss.loseContext();
  });
  await page.waitForFunction(() => window.restored);
  await drawn();
  await btn('Find a point').waitFor();
  const after = await page.evaluate(() => ({
    same:window.firstMap === window.__map,
    old:window.prior.filter(w => window.activeTiles.has(w)).length,
    trip:!!window.__map.getSource('trip-path'),
    centre:window.__map.getCenter().toArray().map(n => +n.toFixed(5)),
  }));
  assert.deepEqual(after, {same:true,old:0,trip:true,centre:[174.785,-41.286]});
  assert.deepEqual(await page.evaluate(() => window.__map.getSource('trip-path').getData()),original);
  assert.equal(indexLoads,priorCount+1,'context restore must reuse the valid directory');
  await shot('renderer-restored');
  console.log('PASS restored WebGL, new workers and the same planner and camera');
  // Only a cached coarser level of the same sheet covers this close-up.
  const visit = async (center,zoom) => page.evaluate(({center,zoom}) => {
    window.__topoStatus.length = 0;
    window.__map.jumpTo({center, zoom});
  },{center,zoom});
  const local = async (flag) => {
    await page.context().setOffline(flag);
    await page.waitForFunction(flag => navigator.onLine !== flag,flag);
  };
  const ridge = [174.063, -39.297];
  await visit(ridge,11.55);
  await drawn();
  const level = await page.evaluate(() => window.__topoStatus.at(-1).area.level);
  assert.ok(level>0);
  await local(true);
  await visit(ridge,14);
  await page.waitForFunction(() => window.__topoStatus.at(-1)?.tiles.reduced);
  await drawn();
  assert.equal(await page.evaluate(() => window.__topoStatus.at(-1).area.level),level);
  await page.getByText('Offline · Reduced Topo detail').waitFor();
  await shot('offline-cached-level');
  await local(false);
  await page.waitForFunction(() => window.__topoStatus.at(-1)?.area?.level === 0);
  await drawn();
  console.log('PASS cached Topo detail, automatic upgrade on reconnect');
  // Only the Topo250 sheet of a different region has been visited.
  const lake = [167.907,-44.91];
  await visit(lake,10.7);
  await page.waitForFunction(() => window.__topoStatus.at(-1)?.pack === 'Topo250');
  await drawn();
  await page.evaluate(() => { window.parkOverview = []; window.parkedFresh = false; });
  await visit([174.75,-36.86],10.5);
  await page.waitForFunction(() => window.parkedFresh);
  await local(true);
  await visit(lake,14);
  await btn('Wider map').waitFor();
  const release = () => page.evaluate(async () => {
    const requests = window.parkOverview;
    delete window.parkOverview;
    return (await Promise.all(requests.map(send => send()))).filter(Boolean).length;
  });
  assert.ok(await release(), 'late requests should fail offline');
  await page.waitForFunction(() => {
    const s = window.__topoStatus.at(-1);
    return s?.pack === 'Topo50' && s.tiles.unavailable && !s.tiles.shown && !s.net.inflight;
  }).catch(async error => {
    console.log('Missing-area status', await page.evaluate(() => window.__topoStatus.slice(-4)));
    throw error;
  });
  await shot('offline-uncached');
  await click('Wider map');
  await page.waitForFunction(() => window.__map.getZoom() < 11.1 && window.__topoStatus.at(-1)?.pack === 'Topo250');
  await drawn();
  await shot('offline-wider');
  assert.deepEqual(await page.evaluate(() => window.__map.getSource('trip-path').getData()),original);
  await local(false);
  console.log('PASS wider view recovers the cached sheet and keeps the route');

  // The connection now returns *before* the old overview is next updated.
  // A queued failure from the old connection must not blank the next view.
  const city = [172.62,-43.54];
  await page.evaluate(() => { window.parkOverview = []; window.parkedFresh = false; });
  await visit(city,10.5);
  await page.waitForFunction(() => window.parkedFresh);
  await local(true);
  await visit(ridge,14);
  await page.waitForFunction(() => window.__topoStatus.at(-1)?.pack === 'Topo50');
  await drawn();
  assert.ok(await release(), 'stale overview requests should have failed offline');
  await local(false);
  await visit(city,10.5);
  await page.waitForFunction(() => {
    const s = window.__topoStatus.at(-1);
    return s?.pack === 'Topo250' && s.tiles.shown && !s.tiles.unavailable && !s.net.inflight;
  },undefined,{timeout:15000}).catch(async error => {
    console.log('Reconnected overview',await page.evaluate(() => window.__topoStatus.at(-1)));
    throw error;
  });
  await drawn();
  console.log('PASS reconnect before returning to an overview with queued failures');
}
