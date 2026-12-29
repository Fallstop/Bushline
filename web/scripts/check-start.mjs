import assert from 'node:assert/strict';

/** Open the site zoomed out on Topo250, whose pack cannot be had, and come close enough for Topo50. */
export async function checkStart({ page, site, shot, errors }) {
  const opened = site + '/#map=9/-38.684/176.07';
  const pointer = '**/topo/topo250.json', pack = '**/topo/*topo250-*.tpk';
  const cases = [
    ['its pointer fails', pointer, (route) => route.fulfill({ status: 500 })],
    ['none is published', pointer, (route) => route.fulfill({ status: 404 })],
    ['its header fails', pack, (route) => route.fulfill({ status: 503 })],
    ['its header never comes', pack, () => {}],
  ];
  await page.addInitScript(() => { window.__topoStatus = []; });
  for (const [what, url, answer] of cases) {
    await page.route(url, answer);
    await page.goto('about:blank');
    await page.goto(opened);
    const state = (want) => page.waitForFunction((want) => window.__topoStatus.at(-1)?.state === want, want, { timeout: 25000 });
    await state('too-wide');
    await page.waitForFunction(() => window.__map.getStyle().layers.some((l) => l.source === 'vector' && l.layout?.visibility !== 'none'));
    await shot('start-without-overview');
    // By hand, as a visitor would, and by enough that only Topo50 serves the view.
    await page.evaluate(() => window.__map.easeTo({ zoom: 13.6, duration: 300 }));
    await state('drawing');
    const last = await page.evaluate(() => window.__topoStatus.at(-1));
    assert.equal(last.pack, 'Topo50');
    assert.ok(last.tiles.shown > 0 && !last.tiles.unavailable);
    await page.unroute(url, answer);
    // The browser itself writes of a refused request.
    for (const e of errors.splice(0)) assert.match(e, /^Failed to load resource: .* status of (500|503|404)/);
    console.log(`PASS opened on Topo250 when ${what}: another map at once, Topo50 close in`);
  }
}

/** Open the site as a first visit does, on the whole country, which MapLibre draws from OpenStreetMap's tiles. */
export async function checkFirstVisit({ page, site, errors }) {
  await page.addInitScript(() => { if (location.protocol !== 'about:') localStorage.clear(); });
  const worker = '**/assets/maplibre-gl-worker-*.js', release = '**/v1/release';
  const open = async () => {
    await page.goto('about:blank');
    await page.goto(site);
  };
  const drawn = () => page.waitForFunction(() => window.__map?.loaded() && window.__map.queryRenderedFeatures().some((f) => f.source === 'vector'));

  // The letters of the labels, and then the megabytes that only pages and search need, which a slow
  // link would share with the map.
  const asked = new Set();
  page.on('request', (request) => {
    const name = /\/(places|doc-guide|0-255)\.(json|pbf)$/.exec(request.url())?.[1];
    if (name) asked.add(name);
  });
  let go;
  const held = new Promise((resolve) => { go = resolve; });
  await page.route(worker, async (route) => { await held; await route.fallback(); });
  await open();
  await page.waitForFunction(() => window.__map);
  await page.waitForTimeout(1500);
  assert.deepEqual([...asked], ['0-255'], 'asked for before the map was drawn');
  go();
  await drawn();
  for (let i = 0; asked.size < 3 && i < 50; i++) await page.waitForTimeout(100);
  assert.equal(asked.size, 3);
  await page.unroute(worker);
  console.log('PASS first visit: place names and the guide follow the map');

  // The worker's script alone is lost, which nothing on the page can tell: it is asked for again.
  let lost = false;
  await page.route(worker, (route) => {
    if (lost) return route.fallback();
    lost = true;
    return route.abort();
  });
  await open();
  await drawn();
  await page.unroute(worker);
  console.log('PASS first visit: the map is drawn although the script of its worker was lost once');

  // The network goes once the app's code is in: nothing that failed then is used again.
  for (const url of [worker, release]) await page.route(url, (route) => route.abort());
  await open();
  const retry = page.getByRole('button', { name: 'Retry', exact: true });
  await retry.waitFor();
  for (const url of [worker, release]) await page.unroute(url);
  await retry.click();
  await drawn();
  for (const e of errors.splice(0)) assert.match(e, /^Failed to load resource: net::ERR_FAILED|Worker failed to load/);
  console.log('PASS first visit: the map is drawn after a retry');
}
