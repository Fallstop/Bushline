// Headless smoke test for the bundled prototype.
// Run: PLAYWRIGHT_CORE=/path/to/node_modules/playwright-core [CHROME=/path/to/chrome] node tests/smoke.mjs
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_CORE || 'playwright-core');
const file = 'file://' + join(dirname(fileURLToPath(import.meta.url)), '..', 'index.html');
const failures = [];
const check = (ok, msg) => { console.log((ok ? 'ok   ' : 'FAIL ') + msg); if (!ok) failures.push(msg); };

const browser = await chromium.launch(process.env.CHROME ? { executablePath: process.env.CHROME } : {});
const page = await browser.newPage({ viewport: { width: 360, height: 860 } });
const errors = [];
page.on('pageerror', e => errors.push(e.message));
page.on('console', m => m.type() === 'error' && errors.push(m.text()));
page.on('request', r => !r.url().startsWith('file:') && !r.url().startsWith('data:') && errors.push('network: ' + r.url()));
await page.goto(file);
await page.waitForSelector('#mw-main:not(.loading)');

// Every visible, enabled button must do something.
const deadButtons = () => page.evaluate(() => [...document.querySelectorAll('#app button')]
  .filter(b => b.offsetParent && !b.disabled && typeof b.onclick !== 'function')
  .map(b => b.id || b.className || b.textContent.trim()));
const auditDead = async where => { const d = await deadButtons(); check(d.length === 0, `no dead buttons: ${where} ${d.join(', ')}`); };
const click = async (sel, wait = 250) => { await page.click(sel); await page.waitForTimeout(wait); };
const text = sel => page.textContent(sel);

await auditDead('map');
check((await text('.concept-strip')).includes('Interactive concept · simulated data'), 'concept label present');
check(await page.evaluate(() => document.querySelector('#img-topo').getAttribute('href').startsWith('data:image/png')), 'terrain painted locally');

await click('#btn-layers');
await auditDead('layers');
for (const l of ['osm', 'imagery', 'terrain3d', 'topo']) {
  await click(`.layer-opt[data-layer="${l}"]`);
  check(await page.evaluate(id => document.querySelector('#map-main').dataset.layer === id, l), `layer ${l}`);
}
await click('#lp-close');

const vb0 = await page.getAttribute('#map-main', 'viewBox');
await click('#z-in');
check(vb0 !== (await page.getAttribute('#map-main', 'viewBox')), 'zoom changes view');

await page.fill('#q', 'moturau');
await click('#q-results button[data-i]');
check((await text('#sheet .title')).includes('Moturau Hut'), 'search selects hut');
await auditDead('hut sheet');
await click('#h-entry', 400);
check((await text('.panel .title')).includes('Moturau Hut'), 'hut entry opens');
await auditDead('hut entry');
await click('.panel .back', 300);

await click('#h-close');
const box = await page.locator('#sh-sec').boundingBox();
await page.mouse.click(box.x + box.width * 0.4, box.y + box.height / 2);
check(/km \d/.test(await text('#sr-l')), 'section scrub reads km');

await click('#btn-plot');
const mb = await page.locator('#map-main').boundingBox();
for (const [fx, fy] of [[0.3, 0.35], [0.5, 0.25], [0.6, 0.3]]) await page.mouse.click(mb.x + mb.width * fx, mb.y + mb.height * fy);
await page.waitForTimeout(200);
check((await text('#sheet .eyebrow')).includes('3 points'), 'plot adds points');
await auditDead('plot');
await click('#p-undo');
check((await text('#sheet .eyebrow')).includes('2 points'), 'plot undo');
await click('#p-save');
await click('.tab[data-tab="guide"]');
await click('#v-guide .seg button[data-s="routes"]');
check((await page.locator('#g-list .entry').count()) === 1, 'saved route listed');
await auditDead('guide routes');

// Regression: save two, delete the first, save another, then deleting the newest must not remove the older one.
const plotRoute = async pts => {
  await click('.tab[data-tab="map"]');
  await click('#btn-plot');
  const b = await page.locator('#map-main').boundingBox();
  for (const [fx, fy] of pts) await page.mouse.click(b.x + b.width * fx, b.y + b.height * fy);
  await page.waitForTimeout(200);
  check((await text('#sheet .eyebrow')).includes(`${pts.length} points`), `plot ${pts.length} points for regression route`);
  await click('#p-save');
  await click('.tab[data-tab="guide"]');
  await click('#v-guide .seg button[data-s="routes"]');
};
const routes = () => page.$$eval('#g-list .entry', es => es.map(e => ({
  name: e.querySelector('.entry-name').textContent, km: e.querySelector('.cat b').textContent, id: e.querySelector('[data-del]').dataset.del })));
await plotRoute([[0.35, 0.3], [0.55, 0.45]]);
await click('#g-list [data-del]');
await plotRoute([[0.3, 0.25], [0.45, 0.5], [0.62, 0.4]]);
const before = await routes();
check(before.length === 2 && new Set(before.map(r => r.id)).size === 2 && new Set(before.map(r => r.name)).size === 2,
  'route ids and names unique after delete ' + JSON.stringify(before));
await click(`#g-list [data-del="${before[1].id}"]`);
const after = await routes();
check(after.length === 1 && after[0].id === before[0].id && after[0].km === before[0].km, 'deleting newest route keeps the older one');
await click('#v-guide .seg button[data-s="tracks"]');
await click('.entry[data-h="kepler"]', 400);
await auditDead('kepler entry');
await click('.day[data-a="iris"]', 300);
check((await text('#v-follow')).includes('Iris Burn Hut → Moturau Hut'), 'day opens follow setup');

await click('.tab[data-tab="offline"]');
await auditDead('offline download');
await click('.dl-mode button[data-m="corridor"]');
const est1 = await text('#dl-foot b');
await page.fill('#corr', '4');
await page.dispatchEvent('#corr', 'input');
check(est1 !== (await text('#dl-foot b')), 'corridor width changes estimate');
await click('#dl-layers [data-l="2"][data-k="2"]');
await click('#dl-go', 1200);
check((await text('#dl-foot')).includes(' of '), 'download progresses');
await click('#dl-pause', 600);
const paused = await text('#dl-foot b');
await page.waitForTimeout(700);
check(paused === (await text('#dl-foot b')) && (await text('#dl-foot')).includes('Paused'), 'pause holds progress');
// Regression: a paused job still owns its coverage, so the width cannot change under it.
check(await page.evaluate(() => document.querySelector('#corr').disabled), 'corridor slider locked while paused');
await page.evaluate(() => { const r = document.querySelector('#corr'); r.value = '1'; r.dispatchEvent(new Event('input')); });
check((await text('#corr-out')) === '4 km' && (await page.inputValue('#corr')) === '4', 'paused job keeps corridor width');
await click('.dl-mode button[data-m="sheets"]');
check(!(await text('#toast')).includes('Pause'), 'lock message does not suggest pausing');
check(await page.evaluate(() => document.querySelector('.dl-mode [data-m="corridor"]').getAttribute('aria-pressed') === 'true'), 'paused job keeps coverage mode');
await click('#dl-pause');
await page.waitForFunction(() => document.querySelector('#dl-go'), null, { timeout: 30000 });
check(!(await page.evaluate(() => document.querySelector('#corr').disabled)), 'corridor slider unlocked after finish');
await click('#v-offline .seg button[data-s="storage"]');
check((await text('#off-st')).includes('Kepler corridor ± 4 km'), 'finished pack in storage with captured width');
await auditDead('storage');
await click('[data-act="ask"]');
await click('[data-act="del"]');
check(!(await text('#off-st')).includes('Kepler corridor'), 'pack deleted');
await click('[data-act="update"]', 2400);
check((await text('#off-st')).includes('Tongariro') && !(await text('#off-st')).includes('Update available'), 'pack update completes');

await click('.tab[data-tab="follow"]');
await click('.rung[data-i="2"]');
await click('.rung[data-i="5"]');
await click('#f-start', 1200);
await auditDead('following');
check(/\d+° [NESW]/.test(await text('#n-heading')), 'heading shown');
const n1 = await text('#n-left');
await click('#n-speed');
await page.waitForTimeout(1200);
check(n1 !== (await text('#n-left')), 'simulated walk advances');
await click('#n-orient');
check((await text('#n-orient-t')) === 'North up', 'orientation toggles');
await click('#n-drift');
check((await text('#n-alert')).includes('Off track'), 'drift warns');
await click('#n-acc', 400);
check((await page.locator('#sky .sat').count()) > 10, 'sky plot drawn');
await auditDead('gnss');
await click('.cons[data-c="R"]');
check((await page.locator('#sky .sat').count()) < 33, 'constellation filter');
await click('.panel .back', 300);
await click('#n-end');
check(!(await page.locator('.tab .live').count()), 'end following');

// Regression: a calibration started before End must not touch the cleared or a replacement session.
await click('#f-start', 300);
await click('#n-cal', 300);
await click('#n-end', 2600);
const errsAfterEnd = errors.length;
await click('#f-start', 300);
await click('#n-cal', 300);
await click('#n-end', 300);
await click('#f-start', 2600);
check(errsAfterEnd === 0 && (await text('#n-acc-sub')).includes('Compass low') && (await page.locator('#calib').isHidden()),
  'calibration timer cancelled by end ' + errors.join(' | '));
await click('#n-end');

await click('.rung[data-i="4"]');
await click('.rung[data-i="5"]');
await click('#f-start');
await click('#n-speed'); // 60× → 300×
await page.waitForSelector('.alert.arrived', { timeout: 30000 });
check((await text('#n-alert')).includes('Arrived at Iris Burn Hut'), 'arrival shown');
// Regression: repaints after arrival must keep the arrival card and its actions.
await click('#n-orient');
await click('#n-drift');
check((await text('#n-alert')).includes('Arrived at Iris Burn Hut') && (await page.locator('#n-hut, #n-next-sec').count()) === 2,
  'arrival survives orientation and drift repaint');
await auditDead('arrival');
await click('#n-hut', 400);
check((await text('.panel .title')).includes('Iris Burn'), 'arrival opens entry');
await click('.panel .back', 300);
await click('#n-next-sec', 400);
check((await text('.nav-title')).includes('Iris Burn Hut → Moturau Hut'), 'next section starts after repaint');
await click('#n-end');
await page.focus('.tab[data-tab="follow"]');
await page.keyboard.press('ArrowLeft');
check(await page.evaluate(() => !document.querySelector('#v-offline').hidden), 'arrow keys move between tabs');

check(errors.length === 0, 'no console errors or network requests ' + errors.join(' | '));
await browser.close();
console.log(failures.length ? `\n${failures.length} failed` : '\nall passed');
process.exit(failures.length ? 1 : 0);
