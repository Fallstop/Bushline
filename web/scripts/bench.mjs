#!/usr/bin/env node
// Measures the site in headless Chrome: load milestones (cold and warm cache), transfer sizes,
// and frame times over a scripted pan and zoom. See docs/web-performance.md for how to read it.
//
//   node scripts/bench.mjs --url http://127.0.0.1:4173 [--view topo50] [--runs 3] [--cpu 4]
//                          [--net fast4g] [--device phone] [--move] [--out results.json]
//                          [--cdp http://localhost:9222]   an already running browser instead
//
// Never point --view osm at a public tile server: the site's own OSM layer comes from Bushline's.

import { chromium } from 'playwright-core';
import { writeFileSync } from 'node:fs';
import { loadavg } from 'node:os';

const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i < 0 ? fallback : (process.argv[i + 1] ?? true);
};
const has = (name) => process.argv.includes(`--${name}`);

const VIEWS = {
  // Dense Topo50 (Marlborough Sounds), Topo250, and the first visit's whole country (too wide for vector Topo).
  topo50: '#map=13/-41.25/173.95',
  topo250: '#map=9.5/-41.3/173.9',
  country: '',
};
// Latency ms, down and up in bits per second (Chrome DevTools' presets).
const NETS = { fast4g: [165, 9e6, 1.5e6], slow4g: [562.5, 1.6e6, 750e3], '3g': [2000, 400e3, 400e3] };
const DEVICES = {
  desktop: { viewport: { width: 1280, height: 800 }, deviceScaleFactor: 1 },
  phone: { viewport: { width: 412, height: 915 }, deviceScaleFactor: 2.625, isMobile: true, hasTouch: true },
};

const base = String(arg('url', 'http://127.0.0.1:4173')).replace(/\/$/, '');
const viewName = String(arg('view', 'topo50'));
const view = VIEWS[viewName] ?? viewName;
const runs = Number(arg('runs', 3));
const cpu = Number(arg('cpu', 1));
const net = arg('net', null);
const device = String(arg('device', 'desktop'));
const settleMs = Number(arg('settle', 60000));

/** Runs in the page before anything else: collects what the app already reports. */
function probe() {
  const b = (globalThis.__bench = { longTasks: [], status: [], raf: null });
  globalThis.__topoStats = [];
  globalThis.__topoStatus = { push: (s) => b.status.push({ t: performance.now(), state: s.state, shown: s.tiles.shown, net: s.net }) };
  try {
    new PerformanceObserver((l) => l.getEntries().forEach((e) => b.longTasks.push({ t: e.startTime, ms: e.duration }))).observe({ type: 'longtask', buffered: true });
  } catch {}
  Object.defineProperty(globalThis, '__map', {
    configurable: true,
    set(m) {
      Object.defineProperty(globalThis, '__map', { value: m, writable: true, configurable: true });
      b.mapCreated = performance.now();
      m.once('render', () => (b.mapFirstRender = performance.now()));
      m.once('load', () => (b.mapLoad = performance.now()));
      m.once('idle', () => (b.mapIdle = performance.now()));
      // OpenStreetMap drawn (where vector Topo does not draw): its layers showing, with their tiles in.
      const osm = setInterval(() => {
        const layers = m.getStyle().layers.filter((l) => l.id.startsWith('vec-') && l.layout?.visibility !== 'none').map((l) => l.id);
        if (!layers.length || !m.isSourceLoaded('vector') || !m.queryRenderedFeatures({ layers }).length) return;
        b.osmDrawn = performance.now();
        clearInterval(osm);
      }, 100);
      // DOC's overlay drawn: any track, hut or campsite on screen (the benchmark views have some).
      const doc = setInterval(() => {
        const layers = m.getStyle().layers.filter((l) => l.id.startsWith('doc-')).map((l) => l.id);
        if (!layers.length || !m.queryRenderedFeatures({ layers }).length) return;
        b.docDrawn = performance.now();
        clearInterval(doc);
      }, 100);
    },
  });
}

/** Read the milestones back, all in ms since navigation start. */
function collect() {
  const b = globalThis.__bench;
  const mark = (n) => performance.getEntriesByName(n).at(-1)?.startTime;
  const stats = globalThis.__topoStats;
  const firstTile = stats.find((f) => f.uploads > 0);
  const nav = performance.getEntriesByType('navigation')[0];
  return {
    ttfb: nav?.responseStart,
    domContentLoaded: nav?.domContentLoadedEventEnd,
    fcp: mark('first-contentful-paint'),
    mapCreated: b.mapCreated,
    mapFirstRender: b.mapFirstRender,
    mapLoad: b.mapLoad,
    mapIdle: b.mapIdle,
    docDrawn: b.docDrawn,
    osmDrawn: b.osmDrawn,
    // What the page took the link for (src/lib/link.ts), which decides the order things load in.
    link: mark('link-slow') != null ? 'slow' : mark('link-fast') != null ? 'fast' : null,
    topoStart: mark('topo-start'),
    topoCompiled: mark('topo-compiled'),
    topoReady: mark('topo-ready'),
    topoFirstFrame: stats.find((f) => f.flags & 1)?.t,
    topoFirstTile: firstTile && firstTile.t + firstTile.render,
    // The last time it became complete: a view can be complete on one pack and then load the other.
    topoComplete: b.status.findLast((s, i) => s.state === 'drawing' && s.shown > 0 && b.status[i - 1]?.state !== 'drawing')?.t,
    topoState: b.status.at(-1)?.state,
    topoNet: b.status.at(-1)?.net,
    longTasks: b.longTasks.length,
    // What each long task spends past 50 ms, over the whole load (not only up to interactive).
    blockingMs: b.longTasks.reduce((s, e) => s + Math.max(0, e.ms - 50), 0),
    longestTaskMs: Math.max(0, ...b.longTasks.map((e) => e.ms)),
  };
}

/** A scripted pan and zoom with linear easing; resolves with rAF gaps and the layer's frame costs. */
async function move() {
  const map = globalThis.__map, b = globalThis.__bench;
  const stats = globalThis.__topoStats;
  const settle = () => new Promise((r) => (map.isMoving() ? map.once('moveend', r) : r()));
  const phases = {};
  const run = async (name, steps) => {
    const from = stats.length, tasks = b.longTasks.length, gaps = [];
    let last = performance.now(), on = true;
    const tick = (t) => {
      if (!on) return;
      gaps.push(t - last);
      last = t;
      requestAnimationFrame(tick);
    };
    requestAnimationFrame((t) => ((last = t), requestAnimationFrame(tick)));
    for (const step of steps) {
      step();
      await settle();
    }
    on = false;
    const frames = stats.slice(from);
    phases[name] = {
      gaps,
      render: frames.map((f) => f.render),
      upload: frames.map((f) => f.uploadMs),
      uploads: frames.reduce((s, f) => s + f.uploads, 0),
      missingFrames: frames.filter((f) => f.missing > 0).length,
      longTasks: b.longTasks.slice(tasks).map((e) => e.ms),
    };
  };
  const linear = (t) => t;
  const w = map.getCanvas().clientWidth, h = map.getCanvas().clientHeight;
  const pan = (dx, dy) => () => map.panBy([dx * w, dy * h], { duration: 900, easing: linear });
  const zoom = (dz) => () => map.easeTo({ zoom: map.getZoom() + dz, duration: 900, easing: linear });
  // Out over new ground (tiles arrive mid-move), then back over ground already seen.
  await run('panFresh', [pan(0.9, 0), pan(0.9, 0), pan(0, 0.9), pan(0.9, 0), pan(0, 0.9), pan(0.9, 0.9)]);
  await new Promise((r) => setTimeout(r, 4000));
  await run('panSeen', [pan(-0.9, -0.9), pan(-0.9, 0), pan(0, -0.9), pan(-0.9, 0), pan(0, -0.9), pan(-0.9, 0), pan(-0.9, 0)]);
  await new Promise((r) => setTimeout(r, 2000));
  await run('zoom', [zoom(1), zoom(1), zoom(-1), zoom(-1), zoom(-1), zoom(1)]);
  return phases;
}

const pct = (xs, p) => {
  if (!xs.length) return null;
  const s = [...xs].sort((a, b) => a - b);
  return s[Math.max(0, Math.ceil((p / 100) * s.length) - 1)];
};
const round = (x, d = 0) => (x == null ? null : Math.round(x * 10 ** d) / 10 ** d);
const median = (all) => {
  const s = all.filter((x) => x != null).sort((a, b) => a - b);
  return s.length ? (s[Math.floor((s.length - 1) / 2)] + s[Math.ceil((s.length - 1) / 2)]) / 2 : null;
};

const KINDS = [
  ['wasm', /\.wasm$/],
  ['js', /\.m?js$/],
  ['css', /\.css$/],
  ['font', /\.woff2?$|\/glyphs\//],
  ['pack', /^\/topo\/.*\.tpk$/],
  ['api', /^\/v1\//],
];
const kindOf = (path) => KINDS.find(([, re]) => re.test(path))?.[0] ?? 'other';

async function load(context, label) {
  const page = await context.newPage();
  const cdp = await context.newCDPSession(page);
  if (cpu > 1) await cdp.send('Emulation.setCPUThrottlingRate', { rate: cpu });
  if (net) {
    const [latency, down, up] = NETS[net];
    await cdp.send('Network.enable');
    await cdp.send('Network.emulateNetworkConditions', { offline: false, latency, downloadThroughput: down / 8, uploadThroughput: up / 8 });
  }
  const sizes = {};
  let requests = 0, bytes = 0;
  const pending = [];
  page.on('requestfinished', (req) => {
    pending.push(
      req.sizes().then((s) => {
        const u = new URL(req.url());
        const kind = u.origin === base || u.host === new URL(base).host ? kindOf(u.pathname) : 'external';
        const n = s.responseBodySize + s.responseHeadersSize;
        sizes[kind] = sizes[kind] ?? { requests: 0, bytes: 0 };
        sizes[kind].requests++;
        sizes[kind].bytes += n;
        requests++;
        bytes += n;
      }, () => {}),
    );
  });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  page.on('console', (m) => m.type() === 'error' && errors.push(m.text()));
  await page.addInitScript(probe);
  await page.goto(`${base}/?hud=0${view}`, { waitUntil: 'load' });
  // Settled: vector Topo has every visible tile, or (where it does not draw) the map is idle.
  const done = `(() => { const b = globalThis.__bench; if (!b) return false; const s = b.status.at(-1)?.state;
    if (s === 'failed') return true;
    if (s === 'drawing' && b.status.at(-1).shown > 0) return true;
    return (s === 'too-wide' || s === 'outside' || !s) && b.mapIdle != null && performance.now() - b.mapIdle > 1500; })()`;
  await page.waitForFunction(done, null, { timeout: settleMs, polling: 100 }).catch(() => errors.push('did not settle'));
  // Late requests (tiles ahead, place names) belong to the visit's cost too.
  await page.waitForTimeout(3000);
  const m = await page.evaluate(collect);
  await Promise.all(pending);
  const result = { label, ...m, requests, bytes, sizes: structuredClone(sizes), errors: [...errors] };
  if (has('shot')) await page.screenshot({ path: `${arg('shot')}-${label}.png` });
  return { page, result };
}

// --cdp drives a browser that is already running (a phone's Chrome, say, after
// `adb forward tcp:9222 localabstract:chrome_devtools_remote`): its own screen, its own profile.
const remote = arg('cdp', null);
const browser = remote
  ? await chromium.connectOverCDP(String(remote))
  : await chromium.launch({
      executablePath: arg('chrome', '/usr/bin/google-chrome-stable'),
      headless: true,
      args: ['--use-angle=vulkan', '--enable-gpu', '--ignore-gpu-blocklist', '--enable-unsafe-webgpu'],
    });

/** A cold start in a profile that cannot be thrown away: the site's cache, storage and service worker cleared. */
async function forget(context) {
  const page = await context.newPage();
  const cdp = await context.newCDPSession(page);
  await cdp.send('Network.clearBrowserCache');
  await cdp.send('Storage.clearDataForOrigin', { origin: base, storageTypes: 'all' });
  await page.close();
}

const out = { view: viewName, device: remote ? 'remote browser' : device, cpu, net, runs: [], loadavg: loadavg()[0], when: new Date().toISOString() };
for (let i = 0; i < runs; i++) {
  const context = remote ? browser.contexts()[0] : await browser.newContext({ ...DEVICES[device], serviceWorkers: has('no-sw') ? 'block' : 'allow' });
  if (remote) await forget(context);
  const cold = await load(context, 'cold');
  let moved = null;
  if (has('move') && i === 0) {
    const phases = await cold.page.evaluate(move);
    moved = Object.fromEntries(
      Object.entries(phases).map(([name, p]) => [
        name,
        {
          frames: p.gaps.length,
          gapP50: round(pct(p.gaps, 50), 1),
          gapP95: round(pct(p.gaps, 95), 1),
          gapP99: round(pct(p.gaps, 99), 1),
          gapMax: round(Math.max(0, ...p.gaps), 1),
          late: p.gaps.filter((g) => g > 25).length,
          renderP50: round(pct(p.render, 50), 2),
          renderP95: round(pct(p.render, 95), 2),
          renderMax: round(Math.max(0, ...p.render), 2),
          uploadMax: round(Math.max(0, ...p.upload), 2),
          uploads: p.uploads,
          missingFrames: p.missingFrames,
          longTasks: p.longTasks.length,
          longTaskMs: round(p.longTasks.reduce((s, x) => s + x, 0)),
        },
      ]),
    );
  }
  // The service worker registers five seconds after load; a return visit has it.
  if (!has('no-sw')) {
    await cold.page.waitForFunction(() => navigator.serviceWorker?.controller != null || navigator.serviceWorker?.getRegistration().then((r) => !!r?.active), null, { timeout: 15000 }).catch(() => {});
    await cold.page.waitForTimeout(1000);
  }
  await cold.page.close();
  const warm = await load(context, 'warm');
  await warm.page.close();
  if (!remote) await context.close();
  out.runs.push({ cold: cold.result, warm: warm.result, move: moved });
  process.stderr.write(`run ${i + 1}/${runs}: cold complete ${round(cold.result.topoComplete ?? cold.result.mapIdle)} ms, warm ${round(warm.result.topoComplete ?? warm.result.mapIdle)} ms\n`);
}
await browser.close();

const KEYS = ['ttfb', 'fcp', 'mapCreated', 'mapFirstRender', 'mapLoad', 'mapIdle', 'osmDrawn', 'docDrawn', 'topoCompiled', 'topoReady', 'topoFirstFrame', 'topoFirstTile', 'topoComplete', 'longTasks', 'blockingMs', 'longestTaskMs', 'requests', 'bytes'];
const table = {};
for (const k of KEYS) table[k] = { cold: round(median(out.runs.map((r) => r.cold[k]))), warm: round(median(out.runs.map((r) => r.warm[k]))) };
out.median = table;
console.log(`\n${viewName} on ${out.device}, cpu x${cpu}, net ${net ?? 'unthrottled'}, ${runs} runs (medians, ms), load average ${out.loadavg.toFixed(1)}`);
console.table(table);
console.log(`link judged: cold ${out.runs.map((r) => r.cold.link).join(', ')}; warm ${out.runs.map((r) => r.warm.link).join(', ')}`);
console.log('cold transfer by kind (first run):');
console.table(out.runs[0].cold.sizes);
console.log('warm transfer by kind (first run):');
console.table(out.runs[0].warm.sizes);
if (out.runs[0].move) console.table(out.runs[0].move);
// The site's hostname stays out of anything written or printed: results get committed and pasted.
const redact = (text) => text.replaceAll(new URL(base).host, '…');
const errors = out.runs.flatMap((r) => [...r.cold.errors, ...r.warm.errors]);
if (errors.length) console.log('errors:', [...new Set(errors)].slice(0, 10).map(redact));
if (arg('out')) writeFileSync(String(arg('out')), redact(JSON.stringify(out, null, 2)));
