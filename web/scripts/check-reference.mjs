import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { join, basename } from 'node:path';
import { gunzipSync } from 'node:zlib';

/** Exercise real worker and UI recovery using the same local release as the trip tests. */
export async function checkReference({page, ready, link, tiles, shot, click}) {
  const release = JSON.parse(await readFile(join(tiles, 'current.json')));
  const record = id => release.datasets.find(d => d.id === id);
  const desc = async id => JSON.parse(await readFile(join(tiles, 'releases', record(id).url.slice(6))));
  const features = async f => JSON.parse(gunzipSync(await readFile(join(tiles,'dataset-objects',basename(f.url))))).features;
  const doc = await desc('doc'), guide = await desc('doc-guide');
  const walk = (await features(guide.files.find(f => f.id === 'walks'))).find(f => f.properties.name === 'Milford Track');
  const huts = doc.files.find(f => f.id === 'huts');
  const sent = f => '/v1/o/' + f.content.sha256 + '.geojson.zst';
  const hut = (await features(huts)).find(f => f.properties.name === 'Clinton Hut');
  const go = id => page.goto(link.replace('/#', '/?doc=' + encodeURIComponent(id) + '#'));
  // Fail a search while a result is pending, without affecting MapLibre or the trip.
  await page.addInitScript(() => {
    window.Worker = class extends Worker {
      constructor(url,options) {
        super(url,options);
        this.reference = String(url).includes('data.worker');
        if (this.reference) window.referenceStarts = (window.referenceStarts ?? 0) + 1;
      }
      postMessage(m,...rest) {
        if (this.reference && m?.type === 'search' && window.breakSearch) {
          window.breakSearch = false;
          this.dispatchEvent(new ErrorEvent('error',{cancelable:true,message:'Test worker stopped'}));
          return;
        }
        super.postMessage(m,...rest);
      }
    };
  });
  const counts = new Map();
  let broken = '/v1/release';
  await page.route('**/v1/**', route => {
    const path = new URL(route.request().url()).pathname;
    counts.set(path, (counts.get(path) ?? 0) + 1);
    if (path === broken) return route.fulfill({ status: 200, body: 'bad integrity' });
    return route.fallback();
  });
  await go(walk.id);
  await page.getByText(/Can’t load the map/).waitFor();
  await page.getByRole('heading', {name: 'DOC guide unavailable'}).waitFor();
  await page.evaluate(() => { window.sameDocument = true; });
  // Keep the same shared page through two separate failures. The catalogue
  // retry loads DOC even if a layer fails, the next retry needs only that layer.
  const layer = release.layers[0].url;
  broken = layer;
  await click('Retry DOC guide');
  await page.getByRole('heading', {name: 'Milford Track', exact:true}).waitFor();
  await page.getByText(/Can’t load the map/).waitFor();
  broken = null;
  await click('Retry');
  await ready();
  await page.getByRole('heading', {name: 'Milford Track', exact:true}).waitFor();
  assert.equal(await page.evaluate(() => window.sameDocument),true);
  for (const f of release.layers) assert.equal(counts.get(f.url), f.url === layer ? 2 : 1);
  assert.equal(counts.get(record('doc-guide').url),1);
  console.log('PASS shared walk retained on catalogue retry, reusing valid layer metadata');
  counts.clear();
  broken = record('doc-guide').url;
  await go(walk.id);
  await ready();
  await page.getByRole('heading', {name: 'DOC guide unavailable'}).waitFor();
  await shot('guide-missing');
  broken = null;
  await click('Retry DOC guide');
  await page.getByRole('heading', {name: 'Milford Track', exact:true}).waitFor();
  assert.equal(counts.get(record('doc-guide').url), 2);
  for (const f of doc.files) assert.equal(counts.get(sent(f)), 1);
  counts.clear();
  broken = sent(huts);
  await go(hut.id);
  await ready();
  await page.getByRole('heading', {name: 'DOC map data unavailable'}).waitFor();
  broken = null;
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await page.getByRole('heading', {name: 'Clinton Hut', exact:true}).waitFor();
  for (const f of doc.files) assert.equal(counts.get(sent(f)), f === huts ? 2 : 1);
  // Topo already names the hut. Its live, tappable DOC point must survive
  // while the second label is hidden, including after a basemap change.
  const hutLabel = visibility => page.waitForFunction(expected => {
    const m = window.__map;
    return !m.isMoving() && m.getLayoutProperty('doc-hut-label','visibility') === expected &&
      m.queryRenderedFeatures({layers:['doc-hut']}).some(f => f.properties.name === 'Clinton Hut');
  },visibility);
  await hutLabel('none');
  await shot('topo-hut');
  await click('Map layers');
  await page.getByRole('radio',{name:'OSM'}).click();
  await hutLabel('visible');
  await page.getByRole('radio',{name:/Vector Topo/}).click();
  await hutLabel('none');
  console.log('PASS Topo uses printed hut name, DOC point remains interactive, street label restored');
  counts.clear();
  broken = record('places').url;
  // Opening a link consumes its page parameter, leaving just the map hash.
  // Force a fresh document so the worker must request the descriptors again.
  await page.goto('about:blank');
  await page.goto(link);
  await ready();
  const input = page.getByLabel('Search places, DOC tracks, huts and campsites');
  await input.fill('Milford Track');
  await page.getByRole('button', {name: /Milford Track.*Walk/i}).first().waitFor();
  await page.getByText('Unavailable · place names').waitFor();
  await shot('partial-results');
  broken = null;
  await click('Retry place names');
  await page.locator('.sheet-body .loading-dots, .missing-data').first().waitFor({state:'detached'});
  assert.equal(await input.inputValue(), 'Milford Track');
  assert.equal(counts.get(record('places').url), 2);
  assert.equal(counts.get(record('doc-guide').url), 1);
  for (const f of doc.files) assert.equal(counts.get(sent(f)), 1);
  console.log('PASS guide retry, reconnect, partial search, working layers retained');
  await page.evaluate(() => { window.breakSearch = true; window.existingMap = window.__map; });
  await input.fill('Clinton Hut');
  await page.getByText('Unavailable · DOC map data, place names, DOC guide').waitFor();
  await click('Retry downloads');
  await page.getByRole('button',{name:/Clinton Hut.*hut/i}).first().waitFor();
  assert.equal(await input.inputValue(),'Clinton Hut');
  await page.locator('.sheet-body .loading-dots, .missing-data').first().waitFor({state:'detached'});
  assert.ok(await page.evaluate(() => window.referenceStarts === 2 && window.__map === window.existingMap));
  await page.evaluate(at => window.__map.jumpTo({center:at,zoom:13}),hut.geometry.coordinates);
  await page.waitForFunction(() => {
    const m = window.__map;
    const layers = ['doc-track','doc-track-tramp','doc-track-route'];
    return m.queryRenderedFeatures({layers}).length &&
      m.queryRenderedFeatures({layers:['doc-hut']}).some(f => f.properties.name === 'Clinton Hut');
  });
  console.log('PASS interrupted query, replacement worker, restored markers and tracks on the same map');
  await checkShares({page,click,shot,go,walk,link});
}

async function checkShares({page, click, shot, go, walk, link}) {
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'share', {value: undefined, configurable:true});
    Object.defineProperty(navigator, 'clipboard', {value: {
      async writeText(text) {
        if (window.denyCopy) throw new DOMException('Copy blocked', 'NotAllowedError');
        window.copied = text;
      }
    }});
  });
  const title = (name) => page.getByRole('heading',{name, exact:true}).waitFor();
  const centre = async (at) => {
    await page.waitForFunction(at => {
      const map = window.__map;
      if (!map || map.isMoving()) return false;
      const sheet = document.querySelector('.sheet').getBoundingClientRect();
      const wide = !!document.querySelector('.wide');
      const p = map.project(at);
      return Math.abs(p.x - (innerWidth + (wide ? sheet.right + 8 : 0))/2) < 2 &&
        Math.abs(p.y - (64 + (wide ? innerHeight : sheet.top))/2) < 2;
    },at);
  };
  const name = 'Pūkeko & pā + 2 / #1';
  const point = new URL(link);
  point.hash = 'map=14/-41.29143/174.78491&pin=1&label=' + encodeURIComponent(name);
  await page.goto('about:blank');
  await page.goto(point.href);
  await title(name);
  await centre([174.78491,-41.29143]);
  await page.locator('.maplibregl-marker').first().waitFor();
  assert.equal(new URL(page.url()).hash.includes('label='),false);
  await page.evaluate(() => window.__map.jumpTo({center:[176,-38],zoom:13}));
  await click('Share');
  await page.getByText('Link copied').waitFor();
  const share = await page.evaluate(() => window.copied);
  const fragment = new URLSearchParams(new URL(share).hash.slice(1));
  assert.equal(fragment.get('label'),name);
  assert.equal(fragment.get('map'),'14/-41.291430/174.784910');
  await click('Close');
  await page.goto(share);
  await title(name);
  await centre([174.78491,-41.29143]);
  await page.evaluate(() => { window.denyCopy = true; });
  await click('Share');
  const manual = page.getByRole('textbox',{name:'Link to copy'});
  await manual.waitFor();
  assert.equal(await manual.inputValue(),share);
  await shot('manual-share');
  await click('Done');
  await go(walk.id);
  await title('Milford Track');
  await page.evaluate(() => window.__map.jumpTo({center:[176,-38],zoom:13}));
  await click('Share');
  await page.getByText('Link copied').waitFor();
  const doc = await page.evaluate(() => window.copied);
  assert.equal(new URLSearchParams(new URL(doc).hash.slice(1)).get('doc'),walk.id);
  assert.ok(!doc.includes('-38/176'));
  await page.goto('about:blank');
  await page.goto(doc);
  await title('Milford Track');
  await page.waitForFunction(() => window.__map?.getSource('walk-selected') && !window.__map.isMoving());
  // The walk is framed again when its sheet has its final height.
  const margins = await page.waitForFunction(coords => {
    const map = window.__map, wide = !!document.querySelector('.wide');
    const {top,right} = document.querySelector('.sheet').getBoundingClientRect();
    const margin = coords.reduce((m, point) => {
      const p = map.project(point);
      return Math.min(m, p.x - (wide ? right : 0), innerWidth - p.x, p.y - 60, (wide ? innerHeight : top) - p.y);
    },Infinity);
    return !map.isMoving() && margin > 15 && margin;
  },walk.geometry.coordinates.flat()).then(m => m.jsonValue());
  await shot('shared-walk');
  await click('Close');
  const input = page.getByLabel('Search places, DOC tracks, huts and campsites');
  await input.fill(doc);
  await page.getByRole('button', {name:/Milford Track.*Walk/}).click();
  await title('Milford Track');
  await click('Close');
  await input.fill(share);
  await page.getByRole('button',{name:/Pūkeko & pā/}).click();
  await title(name);
  await centre([174.78491,-41.29143]);
  await click('Close');
  await input.fill('');
  await input.focus();
  await input.evaluate(el => {
    const data = new DataTransfer();
    data.setData('text/plain', 'Ōtari West\n-41.29, 174.78\nNZTM E 1749000 N 5424000\nhttps://www.openstreetmap.org/?mlat=-41.29&mlon=174.78#map=16/-41.29/174.78');
    el.dispatchEvent(new ClipboardEvent('paste', {clipboardData:data, bubbles:true, cancelable:true}));
  });
  await page.getByRole('button',{name:/Ōtari West/}).waitFor();
  await shot('paste-card');
  await input.press('Enter');
  await title('Ōtari West');
  await centre([174.78,-41.29]);
  assert.ok(!new URL(page.url()).hash.includes('label='));
  console.log('PASS shared name, visible pin, copy, blocked clipboard, framed DOC walk, link search and Android paste', Math.floor(margins));
}
