// Screenshot helper: node test/shot.mjs out.png [width] [jsSteps...]
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PW_CORE || '/home/fallstop/Documents/projects/codeslop/node_modules/.pnpm/playwright-core@1.60.0/node_modules/playwright-core');
const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const [out = '/tmp/bl01.png', width = '400', ...steps] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: +width, height: 880 }, deviceScaleFactor: 2 });
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => m.type() !== 'log' && errors.push(m.type() + ': ' + m.text()));
const t0 = Date.now();
await page.goto('file://' + join(root, 'index.html'));
await page.waitForTimeout(400);
console.log('load ms', Date.now() - t0);
for (const s of steps) { await page.evaluate(s); await page.waitForTimeout(600); }
await page.screenshot({ path: out });
console.log(errors.length ? errors.join('\n') : 'no errors');
await browser.close();
