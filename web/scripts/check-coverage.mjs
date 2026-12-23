// Compare the actual byte ranges of each national Topo pack, independent of caches or networking.
// Run after pnpm topo, with the same BUSHLINE_TOPO. The two small headers are the only pack data this needs.
import { basename, join } from 'node:path';
import { homedir } from 'node:os';
import { gunzipSync } from 'node:zlib';
import { open, readFile } from 'node:fs/promises';
import assert from 'node:assert/strict';

const pkg = new URL(`../src/topo/${process.env.BUSHLINE_TOPO === 'rust' ? 'pkg-rust' : 'pkg'}/`, import.meta.url);
const { default: init, trip_outline, tiles_in, tiles_under } = await import(new URL('topo_web.js', pkg));

const root = process.env.BUSHLINE_MAP_DATA ?? join(homedir(), '.local/share/bushline');
const json = async (file) => JSON.parse(await readFile(file, 'utf8'));
const release = (await json(join(root, 'tiles/current.json'))).release;
async function features(dataset, type) {
  const doc = await json(join(root, 'tiles/releases', release, 'datasets', dataset + '.json'));
  const path = doc.files.find((f) => f.id === type).url;
  const data = JSON.parse(gunzipSync(await readFile(join(root,'tiles/dataset-objects',basename(path)))));
  return data.features.filter((f) => f.geometry?.type.endsWith('LineString'));
}
await init({ module_or_path: await readFile(new URL('topo_web_bg.wasm', pkg)) });
const heads = [];
for (const name of ['current','topo250']) {
  const pointer = await json(join(root,'topo-packs', name+'.json'));
  const file = await open(join(root,'topo-packs',basename(pointer.url)));
  const prefix = (await file.read({ length: 12, position: 0 })).buffer;
  const bytes = prefix.readUInt32LE(8);
  assert.ok(bytes > 12 && bytes < 16*1024*1024);
  heads.push((await file.read(Buffer.alloc(bytes), 0, bytes, 0)).buffer);
  await file.close();
}

function contains(outline, x, y) {
  let inside = false;
  for (let i=0, j=outline.length-2; i<outline.length; j=i, i+=2) {
    const a = outline[i], b = outline[i+1], c = outline[j], d = outline[j+1];
    if ((b>y)!==(d>y) && x < (c-a)*(y-b)/(d-b)+a) inside = !inside;
  }
  return inside;
}
const total = (offsets) => offsets.reduce((bytes,v,i) => i%2 ? bytes+v : bytes,0);
function compare(tracks, type) {
  let shaped = 0, smaller = 0, before = 0, after = 0, vertices = 0, extra = 0;
  const results = [];
  for (const { geometry, properties: { name } } of tracks) {
    const parts = geometry.type === 'LineString' ? [geometry.coordinates] : geometry.coordinates;
    const flat = [];
    let w=180, s=90, e=-180, n=-90;
    for (const part of parts) {
      if (flat.length) flat.push(NaN,NaN);
      for (const [x,y] of part) {
        w=Math.min(w,x); s=Math.min(s,y); e=Math.max(e,x); n=Math.max(n,y);
        flat.push(x,y);
      }
    }
    const outline = trip_outline(new Float64Array(flat));
    const dy=500/110500, dx=dy/Math.cos(s*Math.PI/180);
    if (outline.length) {
      shaped++;
      // Every source vertex and a representative margin in all four directions.
      for (const part of parts) for (const [x,y] of part) {
        vertices++;
        assert.ok(contains(outline,x,y),name);
        if (vertices%11===0) for (const [a,b] of [[dx,0],[-dx,0],[0,dy],[0,-dy]]) {
          assert.ok(contains(outline,x+a*0.999,y+b*0.999), 'margin at ' + name);
        }
      }
    }
    let full = 0, tight = 0;
    for (const head of heads) {
      const rectangle = tiles_in(head,w-dx,s-dy,e+dx,n+dy);
      const selected = outline.length ? tiles_under(head,outline) : rectangle;
      full += total(rectangle);
      tight += total(selected);
      const offsets = new Set();
      for (let i = 0; i < rectangle.length; i+=2) offsets.add(rectangle[i]);
      for (let i = 0; i < selected.length; i+=2) if (!offsets.has(selected[i])) {
        if (extra < 3) console.log('extra',name, selected[i], selected[i+1],[w-dx,s-dy,e+dx,n+dy]);
        extra++;
      }
    }
    if (tight < full) smaller++;
    before += full;
    after += tight;
    if (type === 'walks' ? /Abel Tasman Coast Track|Heaphy Track|Routeburn Track$|Milford Track$|Kepler Track$|Tongariro Alpine Crossing$|Paparoa Track$/i.test(name) : tight < full)
      results.push({ name, full, tight, corners:outline.length/2 });
  }
  console.log({ release, type, tracks:tracks.length, shaped, vertices, smaller, before, after, extra });
  console.log(results.sort((a,b) => (b.full-b.tight)-(a.full-a.tight)).slice(0,6));
  assert.ok(shaped && before > after);
  assert.equal(extra, 0);
}

compare(await features('doc', 'tracks'), 'tracks');
compare(await features('doc-guide', 'walks'), 'walks');
