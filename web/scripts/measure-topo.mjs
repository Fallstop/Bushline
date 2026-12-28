// Compare whole WebGL frames under real movement. Read one pixel at the end
// of each timed draw to include GPU completion. Hash full frames outside timing.
import assert from 'node:assert/strict';

const views = [
  ['Sounds', 14, 173.052, -40.956, 0],
  ['Wellington', 13, 174.772, -41.288, 32],
  ['Aoraki', 12.4, 170.145, -43.653, -12],
  ['Milford', 9.1, 167.84, -44.975, 0],
  ['Luxmore', 10.3, 167.62, -45.39, 51],
  ['Taranaki', 11.9, 174.063, -39.28, -40],
];

function observe() {
  localStorage.setItem('bushline', JSON.stringify({version:2, state:{basemap:'topo',
    overlays:{tracks:false, huts:false, campsites:false, hillshade:false}}}));
  window.__topoStats = [];
  // Count what the Topo renderer draws in instances, its lines. MapLibre draws nothing that way.
  const g = WebGL2RenderingContext.prototype;
  window.__geometry = {draws:0, vertices:0};
  for (const method of ['drawElementsInstanced','drawArraysInstanced']) {
    const fn = g[method];
    g[method] = function(...args) {
      window.__geometry.draws++;
      window.__geometry.vertices += args.at(-1) * args[method === 'drawArraysInstanced' ? 2 : 1];
      return fn.apply(this,args);
    };
  }
}

async function run([view, frames]) {
  const [name, zoom, lng, lat, bearing] = view;
  const m = window.__map, g = m.getCanvas().getContext('webgl2');
  const origin = {zoom,center:[lng,lat],bearing};
  const geo = window.__geometry;
  const tick = (pose, allPixels) => new Promise(resolve => {
    let started;
    const w = allPixels ? g.drawingBufferWidth : 1;
    const h = allPixels ? g.drawingBufferHeight : 1;
    const pixels = new Uint8Array(w*h*4);
    m.once('render', () => {
      g.readPixels(0,0,w,h,g.RGBA,g.UNSIGNED_BYTE,pixels);
      const elapsed = performance.now()-started;
      const {render,drawMs,missing} = window.__topoStats.at(-1);
      resolve({elapsed,render,drawMs,missing,...geo,pixels});
    });
    m.jumpTo(pose);
    geo.draws = 0;
    geo.vertices = 0;
    started = performance.now();
    m.redraw();
  });
  const hash = async pixels => {
    const data = new Uint8Array(await crypto.subtle.digest('SHA-256',pixels));
    return [...data].map(n => n.toString(16).padStart(2,'0')).join('');
  };
  let frame;
  m.jumpTo(origin);
  await new Promise(resolve=>setTimeout(resolve,350));
  for (let i=0; i<240; i++) {
    await new Promise(requestAnimationFrame);
    frame = await tick(origin,false);
    const view = window.__lastTopo;
    if (view.pack === (zoom < 11 ? 'Topo250':'Topo50') && view.tiles.shown && !frame.missing && !view.net?.inflight && m.loaded()) break;
  }
  if (frame.missing || !window.__lastTopo.tiles.shown) throw Error('Incomplete test view '+name);
  const first = await hash((await tick(origin,true)).pixels);
  const samples = [];
  const step = 360 / (512 * 2**zoom);
  for (let i=0;i<frames+4;i++) {
    const dx = Math.sin(i*.58)*7, dy = Math.cos(i*.58)*5;
    const {pixels, ...sample} = await tick({zoom,center:[lng+step*dx, lat+step*dy],bearing},false);
    if (i>=4 && !sample.missing && sample.vertices) samples.push(sample);
  }
  const again = await hash((await tick(origin,true)).pixels);
  return { name,first,again,samples };
}

export async function measureTopo(page, link, frames) {
  await page.addInitScript(observe);
  await page.goto(link.split('#')[0]+'#map=14/-40.956/173.052');
  await page.waitForFunction(() => window.__lastTopo?.tiles.shown && window.__map.loaded());
  console.log('renderer',await page.evaluate(()=>window.__lastTopo.backend));
  for (const view of views) {
    const {name, first, again, samples} = await page.evaluate(run,[view,frames]);
    assert.equal(first, again, name+' changed after the round trip');
    assert.ok(samples.length >= frames*.85, name+' missed frames');
    const medians = Object.fromEntries(Object.keys(samples[0]).map(k =>
      [k,samples.map(row => row[k]).sort((a,b)=>a-b)[Math.floor(samples.length/2)]]));
    console.log('topo-sample',JSON.stringify({name,hash:first,n:samples.length,...medians}));
  }
}
