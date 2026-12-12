// Exercise the *built* relief and profile workers against the same national
// fixtures as the Android tests. No network, dev server or test-only API.
import { chromium } from 'playwright-core';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import { surveyOf } from '../src/planner/terrain.ts';
import { HEIGHTS } from '../src/offline/elevation.ts';

const fixture = process.argv[2] ?? fileURLToPath(new URL('../../build/terrain-fixture/national-dem/', import.meta.url));
const dist = fileURLToPath(new URL('../dist/assets/', import.meta.url));
const read = name => readFileSync(join(fixture, name), 'utf8');
const tsv = name => read(name).trim().split('\n').map(row => row.split('\t'));
const tiles = tsv('tiles.tsv');
const checks = tsv('checks.tsv').map(([name,y,x,datum,height]) => ({name, at:[+x,+y], datum, height:+height}));
const layer = JSON.parse(read('layer.json'));
const survey = surveyOf(JSON.parse(read('cells.json')), layer.bushline.sources);
const scripts = new Map(['dem','terrain'].map(name => {
  const file = readdirSync(dist).find(f => f.startsWith(name+'.worker-') && f.endsWith('.js'));
  return ['/'+file, readFileSync(join(dist, file))];
}));
const urls = new Map(tiles.map(([z,x,y]) => ['/'+[z,x,y].join('/'), readFileSync(join(fixture, [z,x,y].join('-')+'.webp'))]));
const origin = 'https://bushline.invalid';
const browser = await chromium.launch({executablePath:process.env.CHROME_BIN,
  args: process.env.BUSHLINE_VULKAN ? ['--use-angle=vulkan','--enable-gpu','--ignore-gpu-blocklist']
    : ['--enable-unsafe-swiftshader','--use-angle=swiftshader','--ignore-gpu-blocklist']});
try {
  const page = await browser.newPage();
  let count = 0;
  await page.route('**/*', async route => {
    const u = new URL(route.request().url());
    if (u.origin !== origin) return route.abort();
    if (u.pathname === '/') return route.fulfill({ contentType:'text/html', body:'<!doctype html><title>National DEM</title>' });
    if (scripts.has(u.pathname)) return route.fulfill({contentType:'text/javascript', body:scripts.get(u.pathname)});
    if (urls.has(u.pathname)) {
      count++;
      return route.fulfill({contentType:'image/webp', body:urls.get(u.pathname)});
    }
    return route.abort();
  });
  await page.goto(origin);
  const result = await page.evaluate(async ({urls, checks, survey, scripts, cacheName}) => {
    const [relief, terrain] = scripts.map(url => new Worker(url));
    const message = (worker, input) => new Promise((resolve, reject) => {
      const timeout = setTimeout(() => reject(Error('Worker timeout')), 15000);
      worker.onerror = e => reject(Error(e.message));
      worker.onmessage = ({data}) => {
        if (data.done) return;
        clearTimeout(timeout);
        if (data.error) reject(Error(data.error)); else resolve(data);
      };
      worker.postMessage(input);
    });
    const rgba = document.createElement('canvas');
    rgba.height = rgba.width = 512;
    const ctx = rgba.getContext('2d', { willReadFrequently:true });
    const hashes = [];
    for (const url of urls) {
      const {data} = await message(relief, {id:1, url});
      ctx.clearRect(0,0,512,512);
      ctx.drawImage(data,0,0);
      data.close();
      const bytes = ctx.getImageData(0,0,512,512).data;
      // The Android fixture hashes little-endian ARGB.
      for (let i = 0; i < bytes.length; i += 4) {
        const r = bytes[i]; bytes[i] = bytes[i+2]; bytes[i+2] = r;
      }
      const digest = await crypto.subtle.digest('SHA-256', bytes);
      hashes.push([...new Uint8Array(digest)].map(x => x.toString(16).padStart(2,'0')).join(''));
    }
    relief.terminate();
    // Each arbitrary probe becomes the first sample of a separate short part.
    const lines = checks.map(({at,name},i) => [at, checks[checks[i+1]?.name === name ? i+1 : i-1].at]);
    survey.verified = new Set(survey.verified);
    const request = {lines, zoom:13, size:512, url:location.origin+'/{z}/{x}/{y}', survey};
    const verify = async () => {
      const {profile:p,missing,tiles} = await message(terrain,request);
      let probe = 0, worst = 0;
      for (let i = 0; i < p.start.length; i++) {
        if (!p.start[i]) continue;
        const c = checks[probe++];
        const datum = !Number.isFinite(p.height[i]) ? 'NO_DATA' : p.verified[i] ? 'NZVD2016' : 'UNVERIFIED';
        if (c.datum !== datum) throw Error(c.name+' probe '+probe+' got '+datum+' expected '+c.datum);
        if (datum !== 'NO_DATA') worst = Math.max(worst,Math.abs(c.height-p.height[i]));
      }
      return {probe, worst, missing, tiles:tiles.length};
    };
    const online = await verify();
    const cache = await caches.open(cacheName);
    await cache.addAll(urls);
    const saved = await verify();
    terrain.terminate();
    return {hashes, online, saved};
  }, { urls:[...urls.keys()], checks, survey:{ ...survey, verified:[...survey.verified] }, scripts:[...scripts.keys()], cacheName:HEIGHTS });
  assert.deepEqual(result.hashes,tiles.map(t => t[4]));
  assert.deepEqual(result.online,result.saved);
  assert.equal(result.online.probe,checks.length);
  assert.equal(result.online.missing,0);
  assert.equal(result.online.tiles,tiles.length);
  assert.ok(result.online.worst <= .00025, 'height error above float32 rounding '+result.online.worst);
  assert.equal(count,3*tiles.length, 'a saved profile must use no tile requests');
  console.log(read('release').trim(), tiles.length*512*512, 'relief pixels match. Online and cached profiles',result.online);
} finally { await browser.close(); }
