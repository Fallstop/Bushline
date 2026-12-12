// Decode the Android writer's output with the decoder used by MapLibre GL JS.
// Test every source vertex in its own tile. Clipped lines can also have new
// vertices on the edges of a neighbour's gutter.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import { VectorTile } from '@mapbox/vector-tile';
import { listed } from '../src/lib/docIndex.ts';
import { DocTiles } from '../src/lib/docTiles.ts';
import { PbfReader } from 'pbf';

const dir = process.argv[2] || fileURLToPath(new URL('../../build/reference-fixture/geometry/', import.meta.url));
const raw = readFileSync(join(dir, 'samples.bin'));
const names = ['tracks', 'huts', 'campsites'];
const sources = names.map(name => {
  const { features } = JSON.parse(readFileSync(join(dir, name + '.geojson')));
  return new Map(features.map(f => [f.properties.assetId, f]));
});
const grids = sources.map((byId, i) => new DocTiles(names[i], Array.from(byId.values(), f => listed(f,names[i]))));
const extent = 8192, world = 2 ** 29;
const address = (x,y) => x * 65536 + y;
const vertex = (x,y) => x * 16384 + y;
const stats = { tiles:0, vertices:0, features:0, subPixelLines:0, closed:0 };
const first = a => Array.isArray(a) ? a.find(v => v != null) : a;
const easy = ['Easy access (wheelchair)', 'Short walk', 'Walking track', 'Great walk/easy tramping track'];

function checkFeature(f, kind, source) {
  assert.ok(source);
  assert.equal(f.type, kind ? 1 : 2);
  assert.equal(f.properties.name, source.properties.name);
  if (!kind) {
    const t = source.properties.characteristics ?? {};
    const cat = first(t.WEB_CATEGORY_TRACK);
    const cls = cat === 'Route' ? 'route' : easy.includes(cat) ? 'walk' : 'tramp';
    const closed = ['CLSD','CLOSED'].includes(first(t.USER_STATUS)?.trim().toUpperCase());
    assert.equal(f.properties.class, cls);
    assert.equal(!!f.properties.closed, closed);
    if (closed) stats.closed++;
  }
  stats.features++;
}

function project([lon, lat], z) {
  const a = lon/360 + .5, b = .5 - Math.asinh(Math.tan(Math.PI/180 * lat)) / (2*Math.PI);
  const n = 2 ** z, x = Math.floor(a*n), y = Math.floor(b*n);
  const u = Math.round(Math.round(a*world) * n * extent / world) - x*extent;
  const v = Math.round(Math.round(b*world) * n * extent / world) - y*extent;
  return [address(x,y), vertex(u,v)];
}

let offset = 0;
for (let z=8; z <= 14; z++) for (const [kind, name] of names.entries()) {
  const cells = new Map();
  while (offset < raw.length && raw.readInt32BE(offset) === kind && raw.readInt32BE(offset+4) === z) {
    const x = raw.readInt32BE(offset+8), y = raw.readInt32BE(offset+12), length = raw.readInt32BE(offset+16);
    offset += 20;
    const native = raw.subarray(offset, offset+length);
    const web = Buffer.from(grids[kind].tile(z,x,y));
    assert.ok(web.equals(native), `Encoding disagreement in ${name} ${z}/${x}/${y} (${web.length} vs ${length})`);
    const tile = new VectorTile(new PbfReader(native));
    offset += length;
    stats.tiles++;
    const points = new Map();
    cells.set(address(x,y), points);
    const layer = tile.layers['doc-' + name];
    if (!layer) continue;
    assert.equal(layer.version, 2);
    assert.equal(layer.extent, extent);
    for (let i=0; i<layer.length; i++) {
      const f = layer.feature(i), id = f.properties.assetId;
      checkFeature(f, kind, sources[kind].get(id));
      if (!points.has(id)) points.set(id, new Set());
      for (const line of f.loadGeometry()) {
        assert.ok(line.length >= (kind ? 1 : 2));
        for (const p of line) {
          assert.ok(p.x >= -2048 && p.x <= 10240 && p.y >= -2048 && p.y <= 10240);
          points.get(id).add(vertex(p.x,p.y));
        }
      }
    }
  }
  for (const [id, {geometry:g}] of sources[kind]) {
    const lines = kind ? [[g.coordinates]] : g.type === 'LineString' ? [g.coordinates] : g.coordinates;
    for (const line of lines) {
      const pts = line.map(p => project(p,z));
      if (!kind && pts.every(([key,v]) => key === pts[0][0] && v === pts[0][1])) {
        stats.subPixelLines++;
        continue;
      }
      for (const [key,v] of pts) {
        assert.ok(cells.get(key)?.get(id)?.has(v), `Missing ${id} vertex ${v} at z${z}, tile ${key}`);
        stats.vertices++;
      }
    }
  }
}
assert.equal(offset, raw.length);
console.log('PASS national DOC geometry', stats);
