import { checkHistory } from './check-history.mjs';
import { checkPlan } from './check-plan.mjs';
import { checkRecovery } from './check-recovery.mjs';
import { checkReference } from './check-reference.mjs';
import { checkFirstVisit, checkStart } from './check-start.mjs';
import { checkDrawing } from './check-draw.mjs';
// Run against pnpm build with a local tile release + pack set. All requests are intercepted
// in a fresh browser context. Never uploads a file, opens a port or needs a deployed site.
import { chromium } from 'playwright-core';
import { checkPersonal } from './check-personal.mjs';
import { zstdFiles } from './dataset-files.mjs';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { open, readFile, mkdir, writeFile } from 'node:fs/promises';
import { basename, join, resolve, sep } from 'node:path';
import { homedir } from 'node:os';
import { fileURLToPath } from 'node:url';

const dist = process.env.BUSHLINE_TEST_DIST ? resolve(process.env.BUSHLINE_TEST_DIST) : fileURLToPath(new URL('../dist/', import.meta.url));
const data = process.env.BUSHLINE_MAP_DATA ?? join(homedir(), '.local/share/bushline');
const packs = join(data, 'topo-packs'), tiles = join(data, 'tiles');
const site = 'https://bushline.test';
const link = site + '/#map=13.6/-38.684/176.07';
const out = process.env.BUSHLINE_SHOTS;
const python = process.env.BUSHLINE_TEST_PYTHON;
const oneTile = fileURLToPath(new URL('../../tooling/maps/release_tile.py', import.meta.url));
const run = promisify(execFile);
const mobile = process.argv.includes('--mobile');
if (out) await mkdir(out, { recursive: true });
const browser = await chromium.launch({
  executablePath: process.env.CHROME_BIN,
  args: process.env.BUSHLINE_VULKAN ? ['--use-angle=vulkan','--enable-gpu','--ignore-gpu-blocklist']
    : ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--ignore-gpu-blocklist'],
});
const page = await browser.newPage({
  viewport: mobile ? { width: 390, height: 844 } : { width: 1366, height: 820 },
  hasTouch: mobile, isMobile: mobile, serviceWorkers: 'block', reducedMotion: 'reduce',
});
const errors = [];
let networkBytes = 0, routeLoads = 0, topoBytes = 0;
const zstd = await zstdFiles(tiles);
// Two suites meet a server from before it had zstd files.
const olderServer = ['--recovery-only', '--country-only'].some((name) => process.argv.includes(name));
const refused = new Set();
await page.route('**/*', async (route) => {
  const request = route.request(), u = new URL(request.url());
  if (u.origin !== site) return route.abort();
  const path = decodeURIComponent(u.pathname);
  try {
    if (path.startsWith('/topo/')) {
      const file = join(packs, basename(path));
      if (path.endsWith('.json')) return await route.fulfill({ path: file, contentType: 'application/json' });
      const m = /^bytes=(\d+)-(\d+)$/.exec(request.headers().range);
      assert.ok(m, 'packs must be ranged');
      const fd = await open(file);
      try {
        const { size } = await fd.stat(), start = Number(m[1]), end = Math.min(size, Number(m[2])+1);
        assert.ok(end > start && end-start <= 16*1024*1024);
        const buffer = Buffer.alloc(end-start);
        await fd.read(buffer, 0, buffer.length, start);
        if (path.endsWith('.tnk')) networkBytes += buffer.length;
        else topoBytes += buffer.length;
        return await route.fulfill({ status: 206, headers: { 'content-type': 'application/octet-stream',
          'content-range': `bytes ${start}-${end-1}/${size}`, 'accept-ranges': 'bytes' }, body: buffer });
      } finally { await fd.close(); }
    }
    if (path.startsWith('/v1/')) {
      if (path.endsWith('.geojson.zst')) {
        const body = olderServer ? undefined : await zstd.body(path);
        if (!body) refused.add(path);
        return await route.fulfill(body ? { body, contentType: 'application/zstd' } : { status: 404 });
      }
      // The page first asks for a gzip only if the browser's cache has it. A route sees that request too: it has not.
      if (path.endsWith('.geojson.gz') && !refused.has(zstd.of(path))) return await route.abort();
      let file;
      if (path === '/v1/release') file = join(tiles, 'current.json');
      else if (path.startsWith('/v1/live/')) file = join(tiles, 'live', basename(path));
      else if (path.startsWith('/v1/o/')) file = join(tiles, path.endsWith('.avif') ? 'media-objects' : 'dataset-objects', basename(path));
      else if (path.includes('/t/')) {
        const [, , , release, , layer, z, x, y] = path.split('/');
        if (!python) return await route.fulfill({ status: 204 });
        const { stdout } = await run(python, [oneTile, tiles, release, layer, z, x, y], { encoding: 'buffer', maxBuffer: 2097152 });
        return await route.fulfill(stdout.length ? { body: stdout, contentType: layer === 'osm' ? 'application/x-protobuf' : 'image/webp' } : { status: 204 });
      }
      else file = resolve(tiles, 'releases', path.slice(6));
      assert.ok(file.startsWith(tiles+sep));
      return await route.fulfill({ path: file, contentType: file.endsWith('.gz') ? 'application/octet-stream' : undefined });
    }
    if (path.includes('topo_net_web_bg')) routeLoads++;
    const file = resolve(dist, path === '/' ? 'index.html' : path.slice(1));
    assert.ok(file.startsWith(dist));
    await route.fulfill({ path: file });
  } catch (error) {
    if (!page.isClosed() && !String(error).includes('closed')) errors.push(String(error));
    await route.abort().catch(() => {});
  }
});
page.on('pageerror', (error) => errors.push(String(error)));
page.on('console', (message) => {
  if (message.type() === 'error') errors.push(message.text().slice(0,200));
  if (process.env.VERBOSE && message.type() !== 'debug') console.log(message.type(), message.text().slice(0,130));
});
page.setDefaultTimeout(12500);
const shot = async (name) => {
  if (!out) return;
  if (['saved','walk-finished','routed','home','directions','follow','follow-walk'].includes(name)) {
    await page.waitForFunction(() => window.__map && !window.__map.isMoving());
    await page.waitForTimeout(260);
  }
  await page.screenshot({ path: join(out, (mobile ? 'm-' : 'd-') + name + '.png') });
};
const btn = (name) => page.getByRole('button', { name, exact: true });
const click = async (name) => mobile ? btn(name).tap() : btn(name).click();
const wait = (ms) => page.waitForTimeout(ms);
const ready = () => page.waitForFunction(() => window.__map?.getLayer('topo-vector') != null);
const add = async (q) => {
  await click('Find a point');
  const field = page.getByLabel('Search for a route point');
  await field.fill(q);
  await field.press('Enter');
  await btn('Find a point').waitFor();
};

async function checkFrame() {
  await page.waitForFunction(() => window.__map?.getSource('trip-path') && !window.__map.isMoving());
  await wait(350);
  const fit = await page.evaluate(async (mobile) => {
    const map = window.__map;
    const collection = await map.getSource('trip-path').getData();
    const points = collection.features.flatMap((f) => f.geometry.coordinates);
    const { top, right } = document.querySelector('.sheet').getBoundingClientRect();
    const pixels = points.map((p) => map.project(p));
    const sides = pixels.reduce((s, p) => [
      Math.min(s[0],p.x-(mobile ? 0 : right)), Math.min(s[1],innerWidth-p.x),
      Math.min(s[2],p.y-60), Math.min(s[3],(mobile ? top : innerHeight)-p.y),
    ], [Infinity,Infinity,Infinity,Infinity]);
    return { sides:sides.map(Math.floor), count:points.length, drawn:map.queryRenderedFeatures({layers:['trip-line','trip-gap']}).length };
  }, mobile);
  console.log('framed line',fit);
  assert.ok(fit.count > 1 && fit.drawn > 0);
  assert.ok(Math.min(...fit.sides) >= 10, 'line clipped by sheet or compass');
}

async function checkFollow() {
  const ctx = page.context();
  await ctx.grantPermissions(['geolocation']);
  const point = { longitude:176.0691, latitude:-38.6239, accuracy:5 };
  await ctx.setGeolocation(point);
  await click('Follow');
  await btn('Start following').waitFor();
  await btn('Show my location').waitFor();
  await checkFrame();
  const endpoints = () => page.evaluate(async () => {
    const map = window.__map;
    return (await map.getSource('trip-nodes').getData()).features.map(p => [p.properties.label, ...p.geometry.coordinates]);
  });
  const next = page.locator('.next-stop');
  await next.getByText('Next · Lake shore').waitFor();
  const original = await endpoints();
  assert.deepEqual(original.map(p => p[0]), ['Start', 'Finish']);
  await shot('choose');
  if (mobile) await click('Expand or collapse the panel');
  await page.locator('.follow-trim summary').click();
  const first = page.getByRole('spinbutton', { name:/Start at/ });
  const last = page.getByRole('spinbutton', { name:/Finish at/ });
  await first.fill('300');
  await last.fill('200');
  assert.ok(await btn('Use this stretch').isDisabled());
  await last.fill('900');
  await shot('choose-part');
  await click('Use this stretch');
  await page.getByText('600 m · As recorded').waitFor();
  assert.equal(await next.getByText('Next · Lake shore').count(), 0);
  await checkFrame();
  const cut = await endpoints();
  assert.notDeepEqual(cut[0], original[0]);
  assert.notDeepEqual(cut[1], original[1]);
  if (mobile) await click('Expand or collapse the panel');
  await page.getByRole('switch',{ name:'Reverse direction' }).click();
  assert.deepEqual((await endpoints()).map(p => p.slice(1)), cut.reverse().map(p => p.slice(1)));
  await page.getByRole('switch',{ name:'Reverse direction' }).click();
  await page.locator('.follow-trim summary').click();
  await click('Whole section');
  assert.deepEqual(await endpoints(), original);
  await btn('Show my location').waitFor();
  await click('Start following');
  const progress = page.getByRole('progressbar', { name:'Distance along route' });
  await progress.waitFor();
  assert.match(await page.locator('.following h1').innerText(), /km left/);
  await next.getByText('Next · Lake shore').waitFor();
  assert.match(await next.innerText(), /9\.2\d km/);
  await wait(600);
  await shot('follow');
  const order = await page.evaluate(() => window.__map.getStyle().layers.map(l => l.id));
  assert.ok(order.indexOf('position-dot') > order.indexOf('trip-numbers'));
  if (mobile) await click('Expand or collapse the panel');
  await page.getByRole('switch',{ name:'Reverse direction' }).click();
  await page.getByRole('heading',{ name:'0 m left' }).waitFor();
  assert.equal(await next.count(), 0);
  await page.getByRole('switch',{ name:'Reverse direction' }).click();
  await next.getByText('Next · Lake shore').waitFor();
  await ctx.setGeolocation({ ...point, accuracy:125 });
  await page.getByRole('heading',{ name:'Low GPS accuracy' }).waitFor();
  assert.equal(await next.count(), 0);
  assert.equal(await progress.count(),0);
  await ctx.setGeolocation({ ...point, longitude:176.105 });
  await page.getByRole('heading',{ name:/from the line/ }).waitFor();
  assert.equal(await progress.count(),0);
  await ctx.setGeolocation(point);
  await progress.waitFor();
  await click('Stop following');
  await btn('Show my location').waitFor();
  console.log('follow: preview, clip, direction, endpoints, no GPS until start, route, reverse, weak and distant fixes, return, automatic release');
}

async function checkWalk() {
  const ctx = page.context();
  await ctx.grantPermissions(['geolocation']);
  const position = async (x, accuracy = 5) => {
    await ctx.setGeolocation({ latitude: -38.685, longitude: x, accuracy });
    await wait(300);
  };
  const count = (n) => page.waitForFunction((n) => document.querySelector('.page-header .t-meta')?.textContent?.includes(n + ' position'), n, { timeout: 6000 });
  await position(176.07);
  await page.goto(link);
  await page.reload();
  await ready();
  await click('Record a walk');
  await shot('walk-start');
  await click('Start recording');
  await btn('Pause').waitFor();
  await position(176.07);
  await count(1);
  await position(176.0701);
  await count(2);
  await position(176.0702);
  await count(3);
  await position(176.08, 100);
  await page.getByText(/Waiting for a recent position/).waitFor();
  await count(3);
  await position(176.0703);
  await count(4);
  await wait(450);
  assert.equal(await page.getByText(/No location fix|Waiting for a location fix/).count(), 0);
  await page.waitForFunction(() => window.__map?.getLayer('trip-live') != null);
  await shot('walking');
  await click('Close');
  await click(/Recording ·/);
  await click('Pause');
  await btn('Resume recording').waitFor();
  await position(176.08);
  await count(4);
  // Hold the same Web Lock as another active tab. Recover without losing or
  // duplicating positions after the competing owner releases it.
  await page.evaluate(() => new Promise((ready) => {
    navigator.locks.request('bushline-walk', () => new Promise((release) => {
      window.unlockWalk = release;
      ready();
    }));
  }));
  await click('Resume recording');
  await page.getByText(/Another tab is using this walk/).waitFor();
  await page.evaluate(() => window.unlockWalk());
  await click('Reopen walk');
  await count(4);
  await click('Resume recording');
  await btn('Pause').waitFor();
  await position(176.08);
  await count(5);
  await position(176.0801);
  await count(6);
  await page.evaluate(() => {
    Object.defineProperty(document, 'hidden', { value: true, configurable: true });
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await btn('Resume recording').waitFor();
  await position(176.081);
  await count(6);
  await page.reload();
  await ready();
  await click(/Walk paused ·/);
  await btn('Resume recording').waitFor();
  await count(6);
  await shot('walk-recover');
  const metres = parseInt(await page.locator('h1').first().innerText());
  assert.ok(metres >= 34 && metres <= 36, 'should exclude the gap, got ' + metres);
  await click('Finish');
  await page.getByLabel('Walk name').fill('Stream crossings');
  await click('Save walk');
  await page.getByText('Recorded walk', { exact: true }).waitFor();
  await page.getByText(/2 segments/).waitFor();
  assert.equal(await btn('Edit route').count(), 0);
  const download = page.waitForEvent('download');
  await click('Export GPX');
  const gpx = await readFile(await (await download).path(), 'utf8');
  assert.equal(gpx.match(/<trkseg>/g)?.length, 2);
  assert.equal(gpx.match(/<time>/g)?.length, 6);
  assert.equal(gpx.includes('<wpt'), false);
  await shot('walk-finished');
  await checkFrame();
  await position(176.08005);
  await click('Show my location');
  await btn('Stop showing my location').waitFor();
  await click('Follow');
  const sections = page.getByRole('combobox',{ name:/Section to follow/ });
  await page.getByText(/Follow · Section 2 of 2/).waitFor();
  assert.equal(await sections.inputValue(),'1');
  await shot('choose-walk');
  if (mobile) await click('Expand or collapse the panel');
  await sections.selectOption('0');
  await click('Start following');
  await page.getByRole('heading',{ name:/from the line/ }).waitFor();
  if (mobile) await click('Expand or collapse the panel');
  await sections.selectOption('1');
  await page.getByRole('progressbar', { name:'Distance along route' }).waitFor();
  await shot('follow-walk');
  await click('Back');
  await btn('Re-centre on my location').waitFor();
  await click('Re-centre on my location');
  await click('Stop showing my location');
  await click('Close');
  await click('Library');
  await click('Walks');
  await page.getByText('Stream crossings', { exact: true }).waitFor();
  await click('Close');
  await page.reload();
  await ready();
  await click('Record a walk');
  await btn('Start recording').waitFor();
  assert.equal(await btn('Resume recording').count(), 0);
  console.log('walk: 6 recorded times, 2 segments, ' + metres + ' m, no bridge, recovered and exported');
}

async function checkExchange() {
  await page.goto(link);
  await ready();
  const drop = async (data) => page.evaluate(data => {
    const transfer = new DataTransfer();
    transfer.items.add(new File([data],'map.gpx',{ type:'application/gpx+xml' }));
    document.querySelector('.sheet').dispatchEvent(new DragEvent('drop',{ bubbles:true, cancelable:true, dataTransfer:transfer }));
  },data);
  const pins = Array.from({length:134},(_,i) =>
    `<wpt lat="-38.68" lon="${(176.07+i*0.0001).toFixed(6)}"><name>${i>=131 ? 'Pūkeko' : 'Stop'} ${i+1}</name><desc>Crossing ${i+1}</desc></wpt>`);
  const gpx = items => `<gpx creator="Bushline">${items.join('')}</gpx>`;
  await drop(gpx(pins));
  await btn('Save 134 to Library').waitFor();
  await click('Clear selection');
  await page.getByLabel('Search GPX').fill('pukeko');
  await click('Select 3 matches');
  await btn('Save 3 to Library').waitFor();
  await page.getByLabel('Search GPX').fill('crossing 134');
  assert.equal(await page.locator('.import-row').count(),1);
  await page.getByLabel('Import Pūkeko 134').uncheck();
  await btn('Save 2 to Library').waitFor();
  await shot('import-filter');
  // Replace a preview with another file of the same name. The checked IDs,
  // query, selection count and camera fit must all belong to the new file.
  const path = '<trk><name>Warning check</name><trkseg><trkpt lat="-38.68" lon="176.07"/>' +
    '<trkpt lat="-38.69" lon="176.08"><type>Bushline straight</type></trkpt>' +
    '<trkpt lat="-38.70" lon="176.08"><type>Bushline closed route</type></trkpt></trkseg></trk>';
  await drop(gpx([path]));
  await page.getByText('Section marked closed in GPX',{exact:true}).waitFor();
  await click('Save 1 to Library');
  await page.getByText('Section marked closed',{exact:true}).waitFor();
  await btn('Follow').waitFor();
  await shot('import-closed');
  await click('Follow');
  await page.locator('.following .caution').filter({ hasText: /marked closed.*no mapped path/ }).waitFor();
  await shot('choose-warning');
  await click('Close');
  await click('Library');
  assert.equal(await page.getByText('Pūkeko 132',{exact:true}).count(),0);
  console.log('PASS GPX replacement, filtered selection and closure');

  const choose = (name,xml) => ({ name, mimeType:'application/gpx+xml', buffer:Buffer.from(xml) });
  await page.getByLabel('Choose GPX file').setInputFiles([
    choose('pins.gpx',gpx(pins.slice(0,2))), choose('route.gpx',gpx([path.replace('Warning check','../Lōng path')]))
  ]);
  await click('Save 3 to Library');
  await click(/Export GPX files/);
  const groups = page.getByRole('switch');
  await groups.first().waitFor();
  const n = await groups.count();
  assert.ok(n >= 2);
  for (let i = 0; i < n; i++) await groups.nth(i).click();
  assert.ok(await btn('Save ZIP').isDisabled());
  for (let i = 0; i < n; i++) await groups.nth(i).click();
  await shot('export-zip');
  const downloading = page.waitForEvent('download');
  await click('Save ZIP');
  const download = await downloading;
  assert.equal(download.suggestedFilename(),'Bushline GPX.zip');
  const file = await download.path();
  assert.equal((await readFile(file)).readUInt32LE(0),0x04034b50);
  if (python) {
    const { stdout } = await run(python,['-c',`import sys, zipfile, xml.etree.ElementTree as ET
with zipfile.ZipFile(sys.argv[1]) as z:
    assert z.testzip() is None
    names = z.namelist()
    assert len(set(names)) == len(names) and all('/' not in n and n.endswith('.gpx') for n in names)
    assert any('Lōng path' in n for n in names)
    roots = [ET.fromstring(z.read(n)) for n in names]
    assert any(d.text == 'Crossing 1' for r in roots for d in r.findall('{*}wpt/{*}desc'))
    assert any(t.text == 'Bushline closed route' for r in roots for t in r.iter() if t.tag.endswith('}type'))
    print(len(names))`,file]);
    assert.ok(Number(stdout) >= 3);
  }
  console.log('PASS multi-file GPX import and ZIP export');
}

try {
  if (process.argv.includes('--history-only')) {
    await checkHistory({page,ready,link,click,btn,shot,add,mobile});
  } else if (process.argv.includes('--plan-only')) {
    await checkPlan({page,ready,link,click,btn,shot,add,mobile});
  } else if (process.argv.includes('--recovery-only')) {
    await checkRecovery({page,link,click,btn,shot,add});
  } else if (process.argv.includes('--start-only')) {
    await checkStart({page,site,shot,errors});
    await checkFirstVisit({page,site,errors});
  } else if (process.argv.includes('--country-only')) {
    await checkCountry();
  } else if (process.argv.includes('--reference-only')) {
    await checkReference({page,ready,link,tiles,shot,click});
  } else if (process.argv.includes('--draw-only')) {
    await page.goto(link);
    await ready();
    await checkDrawing({page,click,btn,shot,mobile});
  } else if (process.argv.includes('--layers-only')) {
    await checkPersonal({page,ready,wait,shot,mobile,link,btn,click});
  } else if (!process.argv.includes('--exchange-only')) {
    if (!process.argv.includes('--walk-only')) await checkTrips();
    await checkWalk();
  }
  if (!process.argv.some(x => x.endsWith('-only') && x !== '--exchange-only')) await checkExchange();
  assert.deepEqual(errors, []);
  console.log('PASS', mobile ? 'phone' : 'desktop');
} catch (e) {
  const view = await page.evaluate(() => {
    const m = window.__map;
    return m && {moving:m.isMoving(),zoom:m.getZoom(),centre:m.getCenter(),loaded:m.loaded(),sources:Object.keys(m.getStyle().sources)};
  }).catch(() => null);
  if (view) console.error('Map at failure',view);
  await shot('error');
  console.error(errors.slice(0,8), (await page.locator('body').innerText()).slice(0,500));
  throw e;
} finally { await browser.close(); }

async function checkCountry() {
  await page.goto(site + '/');
  // For a frame the map has no style yet, and asking after its sources then is an error.
  await page.waitForFunction(() => window.__map?.getSource('vector') && window.__map.isSourceLoaded('vector'));
  async function view(key) {
    await page.waitForFunction(() => window.__map && !window.__map.isMoving() && window.__map.isSourceLoaded('vector'));
    await wait(750);
    // A source can count as loaded before the tiles of a new view are asked for.
    const label = () => window.__map.queryRenderedFeatures({layers:['vec-place-label','topo-place-label']}).some(f => f.properties.name === 'Wellington');
    await page.waitForFunction(label).catch(() => {});
    const camera = await page.evaluate(() => {
      const m = window.__map, wide = !!document.querySelector('.wide');
      const sheet = document.querySelector('.sheet').getBoundingClientRect();
      const sw = m.project([166.4, -47.3]), ne = m.project([178.6, -34.4]);
      const names = m.queryRenderedFeatures({layers:['vec-place-label','topo-place-label']}).map(f => f.properties.name);
      return { zoom:m.getZoom(), margins: [sw.x - (wide ? sheet.right : 0),innerWidth - ne.x,ne.y-54,(wide ? innerHeight : sheet.top)-sw.y], names };
    });
    console.log(key, camera.zoom, camera.margins.map(Math.round), camera.names.slice(0,13));
    await shot(key);
    assert.ok(camera.names.includes('Wellington'));
    assert.ok(camera.margins.every(m => m >= -1));
  }
  await view('country');
  if (mobile) {
    // The list near the map's centre makes the sheet taller. It has to be there as the sheet opens, not when a button is under a finger.
    const top = (frames) => page.evaluate(async frames => {
      while (frames--) await new Promise(requestAnimationFrame);
      return document.querySelector('.sheet').getBoundingClientRect().top;
    }, frames);
    await page.locator('.sheet-grab').press('ArrowUp');
    const opened = await top(3);
    await wait(450);
    assert.equal(await top(0), opened, 'the sheet should not grow after it has opened');
    await page.locator('.sheet-grab').press('ArrowDown');
  }
  await page.evaluate(() => window.__map.jumpTo({center:[176.07,-38.684],zoom:13.4}));
  if (mobile) await page.locator('.sheet-grab').press('ArrowUp');
  await click('Show NZ');
  await wait(150);
  await view('show-nz');
  if (!mobile) return;
  const rotate = async (width, height) => {
    await page.setViewportSize({width, height});
    await page.waitForFunction(w => window.__map.getContainer().clientWidth === w, width);
    await wait(260);
    const errors = await page.evaluate(() => {
      const body = document.querySelector('.sheet-body');
      const bar = document.querySelector('.topbar').getBoundingClientRect();
      return body.scrollWidth - body.clientWidth > 1 || bar.left < 0 || bar.right > innerWidth + 1;
    });
    assert.equal(errors, false, 'controls should fit after rotation');
  };
  for (const [w,h] of [[844,390],[640,360],[320,640],[390,844]]) {
    await rotate(w,h);
    await view('country-' + w);
  }
  const input = page.getByLabel('Search places, DOC tracks, huts and campsites');
  await input.fill('-41.29143,174.78491');
  await input.press('Enter');
  await page.getByRole('button', {name:'Plan from here'}).waitFor();
  /** Once the map has made up for the sheet, how far `at` is from the middle of what the sheet and bar leave. */
  const settled = (at) => page.waitForFunction(at => {
    const m = window.__map, wide = !!document.querySelector('.wide');
    const sheet = document.querySelector('.sheet').getBoundingClientRect();
    const p = m.project(at);
    const off = [p.x - (innerWidth + (wide ? sheet.right + 8 : 0))/2, p.y - ((wide ? innerHeight : sheet.top) + 64)/2];
    return !m.isMoving() && off.every(v => Math.abs(v) < 3) && off;
  }, at).then(off => off.jsonValue());
  for (const [w,h] of [[390,844],[844,390],[640,360],[390,844]]) {
    await rotate(w,h);
    console.log('visible centre offset', w, await settled([174.78491,-41.29143]));
    await shot('pin-' + w);
  }
  const pan = await page.evaluate(() => {
    const m = window.__map;
    m.panBy([90, 45], {animate: false});
    return m.unproject([innerWidth/2, (document.querySelector('.sheet').getBoundingClientRect().top+64)/2]).toArray();
  });
  await rotate(844,390);
  console.log('hand-panned centre offset', await settled(pan));
}

async function checkCollapsed() {
  const sheet = page.locator('.sheet-body.collapsed');
  await sheet.waitFor();
  await page.waitForFunction(() => {
    const header = document.querySelector('.sheet-body.collapsed [data-peek]');
    return header && Math.abs(header.getBoundingClientRect().bottom -
      header.closest('.sheet-body').getBoundingClientRect().bottom) <= 1;
  });
  const handle = page.locator('.sheet-grab');
  await handle.focus();
  await page.keyboard.press('ArrowUp');
  await sheet.waitFor({state: 'detached'});
  await page.keyboard.press('ArrowDown');
  await sheet.waitFor();
  const bounds = await sheet.boundingBox();
  const session = await page.context().newCDPSession(page);
  const x = Math.round(bounds.x + 10), y = Math.round(bounds.y + bounds.height - 8);
  for (const [type, dy] of [['touchStart',0],['touchMove',30],['touchMove',60],['touchEnd',0]]) {
    await session.send('Input.dispatchTouchEvent', {type, touchPoints: type === 'touchEnd' ? [] : [{ x, y: y-dy }]});
  }
  await session.detach();
  await sheet.waitFor({state: 'detached'});
  await handle.focus();
  await page.keyboard.press('ArrowDown');
  await sheet.waitFor();
  await handle.blur();
}

async function checkTrips() {
  await page.goto(link);
  await ready();
  await wait(1600);
  if (mobile) await checkCollapsed();
  await shot('home');
  assert.equal(routeLoads, 0);
  assert.equal(networkBytes, 0);
  await click('Plan a route');
  if (mobile) await checkCollapsed();
  await shot('plan');
  await add('-38.6239, 176.0691');
  await add('-38.685, 176.07032');
  await page.waitForFunction(() => !document.querySelector('button.save-plan')?.disabled);
  await wait(700);
  await shot('routed');
  const distance = await page.locator('.plan-head h1').innerText();
  console.log({ distance, networkBytes, routeLoads, topoBytes });
  assert.ok(/km$/.test(distance) && parseFloat(distance) > 6.5 && parseFloat(distance) < 20);
  assert.ok(networkBytes > 0 && networkBytes < 3000000);
  assert.equal(routeLoads, 1);
  assert.equal(await page.locator('.retry-route').count(), 0);
  if (mobile) await click('Route options');
  if (python) {
    await click('Show elevation');
    await page.locator('.profile-values').waitFor();
    console.log((await page.locator('.profile-values').innerText()).replaceAll('\n',' '));
    await page.getByLabel('Explore elevation along route').focus();
    await page.keyboard.press('ArrowRight');
    await page.locator('.height-pin').waitFor();
    await shot('elevation');
    // Explore a point off-screen at a manually chosen scale and bearing.
    await page.evaluate(() => window.__map.jumpTo({ center:[176.07,-38.62],zoom:14.25,bearing:21 }));
    await page.keyboard.press('End');
    await page.waitForFunction(() => {
      const r = document.querySelector('.height-pin')?.getBoundingClientRect();
      const panel = document.querySelector('.sheet')?.getBoundingClientRect();
      return r && r.top > 70 && r.right < innerWidth-12 && r.left > 12 &&
        r.bottom < innerHeight-12 && (!panel || r.left > panel.right || r.bottom < panel.top);
    }, null, { timeout: 3500 });
    const view = await page.evaluate(() => [window.__map.getZoom(),window.__map.getBearing()]);
    assert.deepEqual(view.map(Math.round), [14,21]);
    await shot('elevation-end');
    await page.locator('.profile-info summary').click();
    await page.getByText(/NZVD2016|height datum|Survey information unavailable/).first().waitFor();
    await click('Elevation');
    await page.evaluate(() => window.__map.jumpTo({ center:[176.07,-38.65],zoom:12,bearing:0 }));
  }
  await click('Undo');
  assert.ok(await btn('Save').isDisabled());
  await click('Redo');
  assert.equal(await page.locator('.plan-head h1').innerText(), distance);
  // Change just one leg and undo it. Name the arrival, then save and open that name again.
  const showPoints = async () => {
    if (mobile && await page.locator('.sheet-body.collapsed').count()) await click('Route options');
  };
  await showPoints();
  const finish = page.locator('.planner .row').filter({ has: page.locator('.node-num') }).last();
  await finish.click();
  if (mobile) await page.waitForFunction(() => {
    const tool = document.querySelector('.point-tools');
    const body = document.querySelector('.sheet-body');
    if (!tool || !body || body.scrollTop > 1) return false;
    const visible = body.getBoundingClientRect(), bounds = tool.getBoundingClientRect();
    return bounds.top >= visible.top && bounds.bottom <= Math.min(innerHeight, visible.bottom) + 1;
  });
  await shot('point-tools');
  await page.getByRole('combobox', { name: 'From point 1' }).selectOption('straight');
  assert.notEqual(await page.locator('.plan-head h1').innerText(),distance);
  await click('Undo');
  assert.equal(await page.locator('.plan-head h1').innerText(),distance);
  await showPoints();
  await finish.click();
  await click('Name');
  await page.getByLabel('Name for point 2').fill('Lake shore');
  await click('Done');
  await page.getByText('Lake shore', { exact: true }).first().waitFor();
  await click('Save');
  await page.getByLabel('Route name', { exact: true }).fill('Wairakei to Taupō');
  await click('Save to Library');
  await btn('Edit route').waitFor();
  await shot('saved');
  await checkFrame();
  await checkFollow();
  await page.reload();
  await ready();
  await page.getByText('Wairakei to Taupō', { exact: true }).first().click();
  await btn('Edit route').waitFor();
  // A restored edit uses its existing line without another routing request.
  const transferred = networkBytes;
  await click('Edit route');
  await page.getByText('Lake shore', { exact: true }).first().waitFor();
  await click('Reverse');
  await click('Undo');
  await click('Close and keep draft');
  await page.reload();
  await ready();
  await click('Resume route');
  await page.waitForFunction(() => document.querySelector('button.save-plan')?.disabled === false);
  assert.equal(await page.locator('.plan-head h1').innerText(),distance);
  assert.equal(networkBytes,transferred);
  await click('Save');
  await click('Save changes');
  await btn('Edit route').waitFor();
  const download = page.waitForEvent('download');
  await click('Export GPX');
  const file = await (await download).path();
  const bytes = await readFile(file);
  if (out) await writeFile(join(out,'route.gpx'),bytes);
  assert.match(bytes.toString(), /<name>Wairakei to Taupō<\/name>/);
  await click('Close');
  await click('Library');
  await page.locator('input[type=file]').setInputFiles({ name: 'bushline.gpx', mimeType: 'application/gpx+xml', buffer: bytes });
  await btn('Save 1 to Library').waitFor();
  await wait(270);
  await shot('import');
  await click('Save 1 to Library');
  await page.getByText('Imported track', { exact: true }).waitFor();
  await click('Close');
  // A ruler tap starts a temporary measurement. Point selection and movement are real
  // MapLibre hit tests, not direct calls into the planner or the state store.
  await click('Measure distance on the map');
  const tapMap = async (x,y) => {
    const px = mobile ? x : x+500, py = y;
    if (mobile) await page.touchscreen.tap(px,py);
    else await page.mouse.click(px,py);
    await wait(360);
  };
  await tapMap(90,260);
  await tapMap(250,410);
  await page.waitForFunction(() => !document.querySelector('button.save-plan')?.disabled);
  const beforeMove = await page.locator('.plan-head h1').innerText();
  assert.match(await page.locator('.plan-next').innerText(),/° true/);
  await tapMap(90,260);
  await click('Move');
  await tapMap(192,230);
  assert.notEqual(await page.locator('.plan-head h1').innerText(),beforeMove);
  await click('Undo');
  assert.equal(await page.locator('.plan-head h1').innerText(),beforeMove);
  await tapMap(90,260);
  await click('Add after');
  await tapMap(180,320);
  await page.getByText('Points · 3', {exact:true}).waitFor();
  await tapMap(180,320);
  await click('Remove');
  await page.getByText('Points · 2', {exact:true}).waitFor();
  await shot('measure');
  await tapMap(262,205);
  await click('Close to measure area');
  const measurement = page.locator('.measure-area strong');
  assert.match(await measurement.innerText(), /Area ≈ .* (ha|km²|m²)$/);
  assert.match(await page.locator('.plan-next').innerText(), /° true/);
  await shot('measure-area');
  await click('Offline map');
  await btn('Your outline').waitFor();
  assert.equal(await btn('Your outline').getAttribute('aria-pressed'), 'true');
  await click('Back');
  await measurement.waitFor();
  await click('Undo');
  await btn('Close to measure area').waitFor();
  await click('Close measurement');
  assert.equal(await btn('Resume route').count(), 0);
  const pinSearch = page.getByLabel('Search places, DOC tracks, huts and campsites');
  await pinSearch.fill('geo:-38.687,176.062');
  await pinSearch.press('Enter');
  await click('Save place');
  await page.getByLabel('Name',{ exact:true }).fill('Lake lookout');
  await page.getByLabel('Notes',{ exact:true }).fill('Water beside the gate');
  await click('Save to Library');
  await click('Edit place');
  await page.getByLabel('Notes',{ exact:true }).fill('Shelter beside the gate');
  await click('Save changes');
  await page.getByText('Shelter beside the gate',{ exact:true }).waitFor();
  await shot('place');
  // Simulate another tab writing to the catalogue between opening a form or
  // reading an item and confirming it. Neither action may clobber the new value.
  const competingEdit = (from, to) => page.evaluate(([from,to]) => new Promise((resolve,reject) => {
    const open = indexedDB.open('bushline-library');
    open.onsuccess = () => {
      const db = open.result;
      const tx = db.transaction('entries','readwrite');
      tx.oncomplete = () => { db.close(); resolve(true); };
      tx.onabort = () => reject(tx.error);
      const store = tx.objectStore('entries');
      const read = store.getAll();
      read.onsuccess = () => {
        const row = read.result.find((r) => r.name === from);
        if (!row) return tx.abort();
        store.put({ ...row, updated:row.updated+1, name:to, note:'Check the bridge' });
      };
    };
  }),[from,to]);
  await click('Edit place');
  await page.getByLabel('Name',{ exact:true }).fill('Shelter copy');
  await competingEdit('Lake lookout','Lookout above lake');
  await click('Save changes');
  await click('Save a copy');
  await page.getByText('Shelter copy',{ exact:true }).first().waitFor();
  await competingEdit('Shelter copy','Gate lookout');
  page.once('dialog',(d) => d.accept());
  await click('Delete place');
  await page.getByText(/Review it before deleting/).waitFor();
  await page.getByText('Gate lookout',{ exact:true }).first().waitFor();
  await click('Edit place');
  await page.getByLabel('Notes',{ exact:true }).fill('Shelter beside the gate');
  await click('Save changes');
  await page.getByText('Shelter beside the gate',{ exact:true }).waitFor();
  console.log('PASS conflicting edits and stale deletion');
  await click('Close');
  await pinSearch.fill('shelter beside');
  await pinSearch.press('Enter');
  await click('Plan from here');
  await click('To');
  await page.context().setGeolocation({ latitude:-38.685,longitude:176.07032,accuracy:8 });
  await page.context().grantPermissions(['geolocation']);
  await click(/Find my location/);
  await click(/My location.*8 m/i);
  await page.waitForFunction(() => document.querySelector('button.save-plan')?.disabled === false);
  await shot('directions');
  await click('Close and keep draft');
  await click('Measure');
  await click('Close measurement');
  await btn('Resume route').waitFor();
}
