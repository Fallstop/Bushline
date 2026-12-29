import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';

/**
 * How DOC's data and the place names reach visitors whose browser and tile server know zstd or do not. With
 * BUSHLINE_TEST_EARLIER, an earlier build of the site, the first visitor kept their offline map with that.
 */
export async function checkDatasets({ visitor, link, mobile, serving, fetched, watch, offline }) {
  const { dist } = serving;
  const opened = link.split('#')[0] + '#map=12/-39.15/175.65'; // Tongariro has tracks and huts.
  const earlier = process.env.BUSHLINE_TEST_EARLIER ? resolve(process.env.BUSHLINE_TEST_EARLIER) : dist;
  const files = () => [...fetched.keys()].filter((path) => path.includes('.geojson.'));
  const ending = (paths, end) => paths.filter((path) => path.endsWith(end)).length;
  const scriptOf = async (root) => /<script type="module"[^>]* src="([^"]+)"/.exec(await readFile(join(root, 'index.html'), 'utf8'))[1];
  const button = (page, name) => page.getByRole('button', { name, exact: typeof name === 'string' });
  const press = (page, name) => mobile ? button(page, name).tap() : button(page, name).click();

  /** Open the site and wait for DOC's layers, a hut, a walk of the guide and a place. */
  async function open(context, root) {
    const page = await context.newPage();
    watch(page);
    fetched.clear();
    await page.goto(opened);
    assert.equal(await page.evaluate(() => new URL(document.querySelector('script[type="module"][src]').src).pathname), await scriptOf(root));
    await page.waitForFunction(() => window.__lastTopo?.tiles?.shown > 0);
    await page.waitForFunction(() => window.__map.queryRenderedFeatures().some((f) => f.source === 'doc-tracks'));
    const search = page.getByLabel('Search places, DOC tracks, huts and campsites');
    for (const [text, row] of [['Mintaro Hut', /Mintaro Hut/], ['Milford Track', /Milford Track.*Walk/i], ['Taupo', /Taupō/]]) {
      await search.fill(text);
      await button(page, row).first().waitFor();
    }
    await search.fill('');
    return page;
  }
  async function save(page) {
    await press(page, 'Library');
    await press(page, 'Offline maps');
    await press(page, 'Save this view');
    await button(page, /^Save ·/).waitFor();
    const quote = await button(page, /^Save ·/).innerText();
    await press(page, /^Save ·/);
    await button(page, 'Open map').waitFor();
    return quote;
  }
  const kept = (page) => page.evaluate(async () => (await (await caches.open('bushline-field-v1')).keys())
    .map((key) => new URL(key.url).pathname).filter((path) => path.includes('.geojson.')));
  /** Without a network, and with nothing left but what was kept on purpose. */
  async function away(context, page, root) {
    await page.evaluate(() => navigator.serviceWorker.ready.then(() => true));
    await (await context.newCDPSession(page)).send('Network.clearBrowserCache');
    await page.close();
    offline(true);
    await context.setOffline(true);
    await (await open(context, root)).close();
    assert.deepEqual(files(), []);
    await context.setOffline(false);
    offline(false);
  }

  serving.dist = earlier;
  serving.zstd = false;
  const first = await visitor();
  let page = await open(first, earlier);
  assert.equal(ending(files(), '.gz'), 8);
  await save(page);
  assert.equal(ending(await kept(page), '.gz'), 8);
  assert.equal(ending(await kept(page), '.zst'), 0);
  console.log('PASS a server without zstd files: the gzip is read, and kept for offline use');

  serving.dist = dist;
  serving.zstd = true;
  await away(first, page, earlier);
  page = await open(first, dist);
  assert.deepEqual(files(), []);
  await page.evaluate(() => window.__map.jumpTo({ center: [175.4, -41.0], zoom: 12 }));
  fetched.clear();
  await save(page);
  assert.deepEqual(files(), []);
  assert.equal(ending(await kept(page), '.gz'), 8);
  assert.equal(ending(await kept(page), '.zst'), 0);
  await away(first, page, dist);
  await first.close();
  console.log('PASS an offline copy with gzip files serves the site of now, online and offline, and nothing is fetched again');

  // Another who was here before, and kept nothing on purpose.
  serving.dist = earlier;
  serving.zstd = false;
  const second = await visitor();
  await (await open(second, earlier)).close();
  serving.dist = dist;
  serving.zstd = true;
  await (await open(second, dist)).close();
  assert.deepEqual(files(), []);
  await second.close();
  console.log('PASS a returning visitor reads the gzip files of the browser’s own cache');

  const third = await visitor();
  page = await open(third, dist);
  assert.equal(ending(files(), '.zst'), 8);
  assert.equal(ending(files(), '.gz'), 0);
  await save(page);
  assert.equal(ending(await kept(page), '.zst'), 8);
  assert.equal(ending(await kept(page), '.gz'), 0);
  await press(page, 'Check map files');
  await page.getByText('All map files passed the check.').waitFor();
  fetched.clear();
  await press(page, 'All maps');
  await away(third, page, dist);
  page = await open(third, dist);
  assert.deepEqual(files(), []);
  await third.close();
  console.log('PASS a new visitor gets and keeps zstd files, and has all their data offline');
}
