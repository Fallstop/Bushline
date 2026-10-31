// Drives every flow with real clicks and checks every data-act has a handler.
// Usage: node test/interactions.mjs [width]
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PW_CORE || '/home/fallstop/Documents/projects/codeslop/node_modules/.pnpm/playwright-core@1.60.0/node_modules/playwright-core');
const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const width = +(process.argv[2] || 400);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width, height: 870 }, hasTouch: false });
const errors = [], unhandled = new Set(), failures = [];
page.on('pageerror', (e) => errors.push(e.stack.split('\n').slice(0, 4).join(' / ')));
page.on('console', (m) => { if (m.type() === 'warning' && m.text().startsWith('Unhandled action')) unhandled.add(m.text()); else if (m.type() === 'error') errors.push(m.text()); });
await page.goto('file://' + join(root, 'index.html'));
await page.waitForTimeout(500);

let n = 0;
const step = async (name, fn) => {
  try { await fn(); n++; } catch (e) { failures.push(`${name}: ${e.message.split('\n')[0]}`); }
};
const click = (sel) => page.click(sel, { timeout: 3000 }).catch((e) => { throw new Error(sel + ' -> ' + e.message.split('\n')[0]); });
const expect = async (cond, msg) => { if (!(await page.evaluate(cond))) throw new Error('expected ' + msg); };
const audit = () => page.evaluate(() => [...document.querySelectorAll('#app [data-act]')].map((e) => e.dataset.act).filter((a) => !BL.act[a]));
const mapClick = async (wx, wy) => {
  await page.waitForTimeout(550); // let map fly-to animations settle
  const [x, y] = await page.evaluate(([a, b]) => { const r = BL.map.el().getBoundingClientRect(); const p = BL.map.w2s(a, b); return [r.left + p[0], r.top + p[1]]; }, [wx, wy]);
  await page.mouse.click(x, y);
};
const missing = new Set();
const check = async () => (await audit()).forEach((a) => missing.add(a));
const small = async () => page.evaluate(() => [...document.querySelectorAll('#app button, #app [role=button]')]
  .filter((b) => b.offsetParent !== null && b.closest('#app') && getComputedStyle(b).visibility !== 'hidden')
  .map((b) => { const r = b.getBoundingClientRect(); return { t: (b.getAttribute('aria-label') || b.textContent).trim().slice(0, 30), w: Math.round(r.width), h: Math.round(r.height) }; })
  .filter((r) => r.w > 0 && (r.h < 40 || r.w < 40)));

await step('explore details', async () => { await check(); await click('[data-act="openHike"][data-id="tnc"]'); await expect(() => BL.st.view === 'hike', 'hike view'); });
await step('section preview', async () => { await check(); await click('[data-act="previewSection"][data-k="1"]'); await expect(() => BL.st.params.sec === 1, 'sec 1'); });
await step('profile scrub', async () => { await page.locator('#pf-hike svg').click({ position: { x: 150, y: 70 } }); await expect(() => !!document.querySelector('#mk-scrub'), 'scrub marker'); });
await step('profile keyboard', async () => { await page.focus('#pf-hike svg'); await page.keyboard.press('ArrowRight'); });
await step('follow', async () => { await click('.sec.on [data-act="follow"]'); await expect(() => BL.st.view === 'follow', 'follow'); await page.waitForTimeout(800); await check(); });
await step('follow controls', async () => {
  await click('[data-act="followPlay"]'); await click('[data-act="followPlay"]');
  await click('[data-act="followOrient"]'); await click('[data-act="followSaver"]'); await click('[data-act="followSaver"]');
  await expect(() => document.querySelector('[data-f="hdg"]').textContent.endsWith('°'), 'heading text');
});
await step('follow pan + recentre', async () => {
  const b = await page.locator('#map').boundingBox();
  await page.mouse.move(b.x + 150, b.y + 300); await page.mouse.down(); await page.mouse.move(b.x + 220, b.y + 340, { steps: 5 }); await page.mouse.up();
  await expect(() => !document.querySelector('.recentre').hidden, 'recentre shown'); await click('.recentre');
});
await step('follow end', async () => { await click('[data-act="followEnd"]'); await expect(() => BL.st.view === 'hike', 'back to hike'); });
await step('tab hikes + search', async () => {
  await click('[data-act="tab"][data-tab="hikes"]'); await check(); await page.fill('#q', 'oturere');
  await expect(() => !!document.querySelector('[data-act="openPoi"]'), 'hut result'); await click('[data-act="openPoi"]');
  await expect(() => BL.st.sel.type === 'poi', 'poi selected'); await check();
});
await step('poi tap on map + plot from', async () => {
  await click('[data-act="clearSel"]'); await page.evaluate(() => BL.map.flyTo({ cx: 300, cy: 300, s: 1.5, rot: 0 }, 0)); await mapClick(318, 262); await expect(() => BL.st.sel.id === 'oturere', 'tap poi');
  await mapClick(280, 330); await expect(() => BL.st.sel.type === 'pin', 'pin'); await check(); await click('.actions [data-act="plotFrom"]');
  await expect(() => BL.st.view === 'plot', 'plot');
});
await step('plot route', async () => {
  await mapClick(120, 258); await mapClick(205, 232); await click('[data-act="plotUndo"]'); await mapClick(233, 201); await check();
  await click('[data-act="plotSnap"]'); await click('[data-act="plotSnap"]');
  await click('[data-act="plotSave"]'); await expect(() => BL.st.view === 'hike' && BL.st.params.id.startsWith('mine'), 'saved route');
});
await step('follow own route', async () => { await click('[data-act="follow"]'); await page.waitForTimeout(400); await click('[data-act="followEnd"]'); });
await step('delete route + undo', async () => { await click('[data-act="deleteRoute"]'); await click('[data-act="toastAction"]'); await expect(() => BL.st.view === 'hike', 'restored'); });
await step('filters', async () => { await click('[data-act="tab"][data-tab="hikes"]'); for (const f of ['great', 'day', 'mine', 'all']) await click(`[data-act="filterHikes"][data-f="${f}"]`); });
await step('off-sheet hike queue', async () => { await click('[data-act="openHike"][data-id="kepler"]'); await check(); await click('[data-act="queueOffSheet"]'); await expect(() => BL.offline.statusFor('kepler'), 'kepler pack'); });
await step('layers', async () => {
  await click('[data-act="tab"][data-tab="explore"]'); await click('[data-act="layers"]'); await check();
  for (const l of ['osm', 'imagery', 'topo']) await click(`[data-act="setBase"][data-layer="${l}"]`);
  for (const k of ['is3d', 'contours', 'pois', 'grid', 'coverage']) { await click(`[data-act="overlay"][data-key="${k}"]`); await click(`[data-act="overlay"][data-key="${k}"]`); }
  await page.keyboard.press('Escape'); await expect(() => document.querySelector('#modal').hidden, 'modal closed');
});
await step('map controls', async () => { for (const a of ['zoomin', 'zoomout', 'locate', 'north', 'sheet', 'sheet']) await click(`[data-act="${a}"]`); });
await step('search button', async () => { await click('[data-act="search"]'); await expect(() => document.activeElement.id === 'q', 'search focused'); });
await step('offline packs', async () => {
  await click('[data-act="tab"][data-tab="offline"]'); await check();
  await click('[data-act="packResume"]'); await click('[data-act="packPause"]'); await click('[data-act="packUpdate"]');
  await click('[data-act="wifiOnly"]'); await click('[data-act="packDelete"]'); await click('[data-act="closeModal"]:not(.modal-scrim)');
  await click('[data-act="packDelete"]'); await click('[data-act="packDeleteYes"]'); await click('[data-act="toastAction"]');
  await click('[data-act="packShow"]'); await expect(() => BL.st.view === 'explore', 'show on map');
});
await step('downloader corridor', async () => {
  await click('[data-act="tab"][data-tab="offline"]'); await click('[data-act="newArea"]'); await check();
  await click('[data-act="dlHike"][data-id="tnc"]'); await page.locator('#dl-width').fill('2000');
  await expect(() => document.querySelector('#dl-w').textContent.includes('2.0'), 'width output');
  await click('[data-act="dlLayer"][data-id="imagery"]'); await click('[data-act="dlDetail"][data-id="imagery"][data-z="17"]');
  const big = await page.evaluate(() => document.querySelector('#dl-total').textContent); if (!/MB|GB/.test(big)) throw new Error('total ' + big);
  await click('#dl-go'); await check(); await click('[data-act="packPause"]'); await click('[data-act="packResume"]'); await click('[data-act="dlDrop"]');
  await click('[data-act="dlCancel"]'); await expect(() => !BL.dl.packId, 'cancelled');
});
await step('downloader grid', async () => {
  await click('[data-act="dlMode"][data-m="grid"]'); await mapClick(210, 280); await mapClick(260, 280);
  await expect(() => BL.dl.cells.size === 2, '2 cells'); await click('[data-act="dlClear"]'); await click('[data-act="dlVisible"]'); await click('#dl-go');
  await page.waitForFunction(() => BL.st.view === 'download' && document.querySelector('.done'), null, { timeout: 30000 }); await check();
  await click('.done [data-act="packShow"]');
});
await step('downloader back', async () => { await click('[data-act="tab"][data-tab="offline"]'); await click('[data-act="newArea"]'); await click('[data-act="dlBack"]'); await expect(() => BL.st.view === 'offline', 'offline'); });
await step('sky', async () => {
  await click('[data-act="tab"][data-tab="gnss"]'); await check(); await page.waitForTimeout(1100);
  await click('.sigrow'); await click('[data-act="satSys"][data-sys="R"]'); await click('[data-act="satSys"][data-sys="R"]');
  await click('[data-act="canopy"]'); await page.focus('.sat'); await page.keyboard.press('Enter');
  await expect(() => !!document.querySelector('.satcard'), 'sat detail');
});
await step('fix chip', async () => { await click('[data-act="tab"][data-tab="explore"]'); await click('.fixchip'); await expect(() => BL.st.view === 'gnss', 'gnss'); });
await step('section complete', async () => {
  await page.evaluate(() => { const s = BL.sections(BL.data.hike('tac'))[0]; BL.go('follow', { id: 'tac', a: s.b - 3, b: s.b }); });
  await page.waitForFunction(() => document.querySelector('.done'), null, { timeout: 5000 }); await check(); await click('.done [data-act="followEnd"]');
});
const tooSmall = await small();
console.log(`steps passed: ${n}, failed: ${failures.length}`);
failures.forEach((f) => console.log('  FAIL', f));
console.log('unhandled actions:', [...missing, ...unhandled].join(', ') || 'none');
console.log('errors:', errors.join(' | ') || 'none');
console.log('targets under 40px on final screen:', JSON.stringify(tooSmall));
await browser.close();
process.exit(failures.length || errors.length || missing.size ? 1 : 0);
