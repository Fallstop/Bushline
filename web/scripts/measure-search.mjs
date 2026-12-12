// Observe the boundary between the actual page and its search worker. Timing
// input and text appearing inside the page excludes Playwright's click waits.
export async function measureSearch(page, link, rounds) {
  await page.addInitScript((profile) => {
    const tasks = window.__searchTasks = [];
    const gl = window.__searchGL = [];
    new PerformanceObserver(list => {
      for (const task of list.getEntries()) tasks.push([Math.round(task.startTime),Math.round(task.duration),task.name]);
    }).observe({type:'longtask',buffered:true});
    if (profile) for (const proto of [WebGLRenderingContext.prototype,WebGL2RenderingContext.prototype]) {
      for (const key of Object.getOwnPropertyNames(proto)) {
        const method = Object.getOwnPropertyDescriptor(proto,key)?.value;
        if (typeof method !== 'function' || key === 'constructor') continue;
        proto[key] = function(...args) {
          const t = performance.now();
          const out = method.apply(this,args);
          const dt = performance.now()-t;
          if (dt > 30) gl.push([key,Math.round(t),Math.round(dt)]);
          return out;
        };
      }
    }
    const marks = window.__searchTrace = {};
    const mark = key => marks[key] ??= Math.round(performance.now());
    window.Worker = class extends Worker {
      constructor(url, options) {
        super(url,options);
        if (!String(url).includes('data.worker')) return;
        this.trace = true;
        mark('worker');
        this.addEventListener('message',({ data }) => {
          if (data.type === 'dataset') mark(data.info.id);
          if (data.type === 'layer') mark(data.kind);
          if (data.type === 'reply' && data.value?.doc?.some(h => h.kind === 'walk')) mark('reply');
        });
      }
      postMessage(data, ...rest) {
        if (this.trace && typeof data?.type === 'string') mark('send-' + data.type);
        return super.postMessage(data,...rest);
      }
    };
    new MutationObserver((_,observer) => {
      if (!marks.input) return;
      for (const row of document.querySelectorAll('button.row')) {
        if (/Milford Track.*Walk/i.test(row.textContent)) { mark('visible'); observer.disconnect(); return; }
      }
    }).observe(document,{subtree:true,childList:true});
    document.addEventListener('input',e => {
      if (e.target.value === 'Milford Track') mark('input');
    },true);
  },!!process.env.SEARCH_PROFILE);
  const cdp = await page.context().newCDPSession(page);
  const samples = [];
  if (process.env.SEARCH_PROFILE) await cdp.send('Profiler.enable');
  for (let n=0; n<rounds; n++) {
    await cdp.send('Network.clearBrowserCache');
    if (process.env.SEARCH_PROFILE) await cdp.send('Profiler.start');
    await page.goto('about:blank');
    await page.goto(link);
    if (process.env.MAP_FIRST) await page.waitForFunction(() => window.__lastTopo?.tiles?.shown > 0);
    await page.getByLabel('Search places, DOC tracks, huts and campsites').fill('Milford Track');
    await page.waitForFunction(() => window.__searchTrace.visible && window.__searchTrace.places);
    await page.waitForFunction(() => window.__lastTopo?.tiles?.shown > 0);
    await page.waitForTimeout(600);
    if (process.env.SEARCH_PROFILE) {
      const {profile} = await cdp.send('Profiler.stop');
      await (await import('node:fs/promises')).writeFile(joinProfile(n),JSON.stringify(profile));
    }
    const entered = await page.evaluate(() => ({
      tasks: window.__searchTasks, gl: window.__searchGL,
      marks: window.__searchTrace, origin: performance.timeOrigin,
      scripts: performance.getEntriesByType('resource').filter(r => r.name.includes('/assets/')).reduce((n,r) => n+r.transferSize,0),
    }));
    const w = page.workers().find(w => w.url().includes('data.worker'));
    const resources = await w.evaluate(origin => {
      const zero = performance.timeOrigin - origin;
      return performance.getEntriesByType('resource').filter(r => r.name.includes('/v1/')).map(r => [
        r.name.slice(-85).split('/').at(-1).slice(0,10), Math.round(zero+r.startTime), Math.round(zero+r.responseEnd),
        r.transferSize, r.encodedBodySize,
      ]);
    },entered.origin);
    console.log('tasks',JSON.stringify({n,tasks:entered.tasks,gl:entered.gl}));
    const { marks, scripts } = entered;
    samples.push({ inputToResult: marks.visible - marks.input, launchToResult: marks.visible, scripts,
      datasets: resources.reduce((n,r) => n+r[3],0) });
    console.log('sample',JSON.stringify({ n,...samples.at(-1),marks,resources }));
  }
  console.log('median',JSON.stringify(Object.fromEntries(Object.keys(samples[0]).map(k =>
    [k,samples.map(s => s[k]).sort((a,b) => a-b)[Math.floor(rounds/2)]]))));
}

function joinProfile(n) { return process.env.BUSHLINE_SHOTS + '/main-' + n + '.cpuprofile'; }
