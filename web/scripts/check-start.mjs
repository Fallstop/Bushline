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
