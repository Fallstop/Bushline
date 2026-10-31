// Screenshot each major screen: node test/views.mjs [width]
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PW_CORE || '/home/fallstop/Documents/projects/codeslop/node_modules/.pnpm/playwright-core@1.60.0/node_modules/playwright-core');
const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const width = +(process.argv[2] || 400), outDir = process.argv[3] || '/tmp';
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width, height: 870 }, deviceScaleFactor: 1.5 });
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => m.type() !== 'log' && errors.push(m.type() + ': ' + m.text()));
await page.goto('file://' + join(root, 'index.html'));
await page.waitForTimeout(700);
const shots = {
  explore: `BL.go('explore')`,
  hut: `BL.st.sel={type:'poi',id:'oturere'}; BL.go('explore')`,
  hikes: `BL.go('hikes')`,
  hike: `BL.go('hike',{id:'tnc',sec:1})`,
  layers: `BL.go('explore'); BL.act.layers()`,
  offline: `BL.closeModal(); BL.go('offline')`,
  download: `BL.go('download',{mode:'corridor',hikeId:'tac'})`,
  grid: `BL.act.dlMode({dataset:{m:'grid'}}); BL.act.dlVisible()`,
  running: `BL.act.dlStart()`,
  follow: `const s=BL.sections(BL.data.hike('tnc'))[1]; BL.go('follow',{id:'tnc',a:s.a,b:s.b})`,
  gnss: `BL.go('gnss')`,
  plot: `BL.go('plot'); for (const [x,y] of [[92,262],[205,232],[256,213],[300,300]]) BL.views.plot.tap(x,y)`,
  threeD: `BL.go('explore'); BL.map.set3D(true); document.querySelector('#mapwrap').classList.add('sky')`,
};
for (const [name, js] of Object.entries(shots)) {
  await page.evaluate(js);
  await page.waitForTimeout(name === 'follow' || name === 'running' ? 2500 : 700);
  await page.screenshot({ path: `${outDir}/bl01-${name}.png` });
  const small = await page.evaluate(() => [...document.querySelectorAll('#app button, #app [role=button], #app input')]
    .filter((b) => b.getClientRects().length && getComputedStyle(b).visibility !== 'hidden')
    .map((b) => { const r = b.getBoundingClientRect(); return `${(b.getAttribute('aria-label') || b.textContent).trim().slice(0, 24)} ${Math.round(r.width)}x${Math.round(r.height)}`; })
    .filter((t) => { const [w, h] = t.split(' ').pop().split('x').map(Number); return w < 40 || h < 40; }));
  if (small.length) console.log(name, 'small targets:', small.join('; '));
}
console.log(errors.length ? errors.join('\n') : 'no errors');
await browser.close();
