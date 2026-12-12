// Time the first rendered layers at Luxmore Hut. Keep the browser's heap measurements
// separate from timings and from the native / GPU storage they do not include.
import assert from 'node:assert/strict';
import { join } from 'node:path';

async function heap(cdp) {
  // A page session sees the page's isolate only. Retained track geometry may live in
  // either the search worker or any of the map workers, so collect and add all of them.
  const sessions = new Map(), pending = new Map();
  let sequence = 0;
  const onAttach = ({ sessionId, targetInfo: t }) => {
    if (t.type === 'worker' && /\/(data\.worker|maplibre)/.test(t.url)) sessions.set(sessionId,t.url.split('/').pop());
  };
  const onReply = ({ message }) => {
    const {id, result, error} = JSON.parse(message);
    if (id && pending.has(id)) {
      pending.get(id)(result,error);
      pending.delete(id);
    }
  };
  function send(sessionId, method) {
    const id = sequence += 1;
    return new Promise((resolve,reject) => {
      pending.set(id,(value,error) => error ? reject(Error(error.message)) : resolve(value));
      const message = JSON.stringify({id,method});
      cdp.send('Target.sendMessageToTarget',{sessionId,message}).catch(reject);
    });
  }
  cdp.on('Target.attachedToTarget',onAttach);
  cdp.on('Target.receivedMessageFromTarget',onReply);
  const attach = autoAttach => cdp.send('Target.setAutoAttach',{autoAttach, waitForDebuggerOnStart:false, flatten:false});
  try {
    await attach(true);
    assert.ok([...sessions.values()].some(url => url.startsWith('data.')), 'Data worker not measured');
    assert.ok([...sessions.values()].some(url => url.startsWith('maplibre')), 'Map worker not measured');
    const totals = { data:0, map:0, arrayBuffers:0 };
    for (const [id,url] of sessions) {
      await send(id,'HeapProfiler.collectGarbage');
      const {usedSize,backingStorageSize} = await send(id,'Runtime.getHeapUsage');
      totals[url.startsWith('data.') ? 'data' : 'map'] += usedSize;
      totals.arrayBuffers += backingStorageSize;
    }
    return { ...totals, count:sessions.size };
  } finally {
    cdp.off('Target.attachedToTarget',onAttach);
    cdp.off('Target.receivedMessageFromTarget',onReply);
    await attach(false);
  }
}

function trace() {
  const m = window.__docMarks = {};
  const mark = k => m[k] ??= Math.round(performance.now());
  window.Worker = class extends Worker {
    constructor(url,options) {
      super(url,options);
      if (!String(url).includes('data.worker')) return;
      this.tiles = new Map();
      this.addEventListener('message',({data}) => {
        if (data.type === 'reply' && this.tiles.has(data.id)) mark('tile-' + this.tiles.get(data.id));
        if (data.type === 'dataset') mark(data.info.id);
        if (data.type === 'layer') mark(data.kind);
      });
    }
    postMessage(data,...args) {
      if (this.tiles && data?.type === 'tile') {
        mark('ask-' + data.kind);
        this.tiles.set(data.id, data.kind);
      }
      return super.postMessage(data,...args);
    }
  };
  Object.defineProperty(window,'__map',{configurable:true,set(map) {
    Object.defineProperty(window,'__map',{value:map,configurable:true,writable:true});
    map.once('render', () => mark('render'));
    map.once('load', () => mark('load'));
    const rendered = () => {
      if (m.tracks && !m.line && map.queryRenderedFeatures({layers:['doc-track','doc-track-tramp','doc-track-route']}).length) mark('line');
      if (m.huts && !m.point && map.queryRenderedFeatures({layers:['doc-hut']}).some(f => f.properties.name === 'Luxmore Hut')) mark('point');
      if (m.line && m.point) map.off('render',rendered);
    };
    map.on('render',rendered);
  }});
}

function traverse() {
  const m = window.__map, steps = [];
  let i=0, then=0, seen=0;
  return new Promise(resolve => {
    // Pan through the Fiordland tracks at z11. Covers new tiles on every other hop.
    m.jumpTo({zoom:11,center:[167.62,-45.39]});
    function next() {
      if (then) {
        steps.push(performance.now()-then);
        if (m.queryRenderedFeatures({layers:['doc-track-overview']}).length) seen++;
      }
      if (i === 24) {
        steps.sort((a,b) => a-b);
        resolve({ medianStep:Math.round(steps[11]), p95Step:Math.round(steps[22]), seen });
        return;
      }
      m.jumpTo({center:[167.62 + i * .023, -45.39 + i * .031]});
      i++;
      then = performance.now();
      function check() {
        if (!m.isSourceLoaded('doc-tracks')) return m.once('render',check);
        requestAnimationFrame(next);
      }
      m.once('render',check);
    }
    m.once('idle',next);
  });
}

export async function measureDoc(page,base,rounds,out) {
  const cdp = await page.context().newCDPSession(page);
  await page.addInitScript(trace);
  const results = [];
  for (let n=0;n<rounds;n++) {
    await cdp.send('Network.clearBrowserCache');
    await page.goto('about:blank');
    await page.goto(base.split('#')[0] + '#map=12.7/-45.385232/167.619159');
    await page.waitForFunction(() => {
      const m = window.__docMarks;
      return m.line && m.point && m['doc-guide'] && m.places && window.__lastTopo?.tiles.shown > 0;
    });
    const marks = await page.evaluate(() => window.__docMarks);
    if (out && !n) await page.screenshot({path:join(out,'luxmore.png')});
    const panning = await page.evaluate(traverse);
    assert.equal(panning.seen, 24, 'A pan completed without visible DOC tracks');
    await page.waitForTimeout(250);
    const memory = await heap(cdp);
    const sample = { ...marks, ...memory, ...panning, retained:memory.data+memory.map+memory.arrayBuffers };
    results.push(sample);
    console.log('doc-sample',JSON.stringify(sample));
  }
  console.log('median',JSON.stringify(Object.fromEntries(Object.keys(results[0]).map(key =>
    [key,results.map(r => r[key]).sort((a,b) => a-b)[Math.floor(rounds/2)]]))));
}
