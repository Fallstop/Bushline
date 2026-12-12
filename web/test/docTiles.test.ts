import { test } from 'node:test';
import assert from 'node:assert/strict';
import { VectorTile } from '@mapbox/vector-tile';
import { PbfReader } from 'pbf';
import { DocTiles } from '../src/lib/docTiles.ts';
import { featureOf, listed, linesOf } from '../src/lib/docIndex.ts';
import { expandLines, storeLines } from '../src/lib/lineBuffer.ts';
import { readFeatures } from '../src/lib/features.ts';
import type { DocFeature } from '../src/lib/types.ts';
import type { LngLat } from '../src/lib/geo.ts';

const track = (coordinates: LngLat[][], name='Te Ara'): DocFeature => ({
  type:'Feature', id:'doc:'+name, geometry:{type:'MultiLineString', coordinates},
  properties:{assetId:name, name, kind:'tracks', characteristics:{WEB_CATEGORY_TRACK:[null,'Route'], USER_STATUS:[' closed ']},
    rawProperties:{unused:'duplicate'}, quality:{DataCaptureAccuracyStr:'default geometry'}},
});
const row = (points: LngLat[],name?:string) => listed(track([points],name),'tracks');
const decode = (bytes: ArrayBuffer) => new VectorTile(new PbfReader(new Uint8Array(bytes)));

test('DOC keeps exact input and disjoint pieces, using a double buffer if necessary', () => {
  const lines: LngLat[][] = [[[179.99,-40.28],[-179.9,-40]], [], [[0.000001,-0.000001],[172,-41]]];
  const a = storeLines(lines);
  assert.ok(a instanceof Int32Array);
  assert.deepEqual(expandLines(a),lines);
  lines[0][1][0] = -179.9000000001;
  const f = track(lines);
  const r = listed(f,'tracks');
  assert.ok(r.line instanceof Float64Array);
  assert.deepEqual(featureOf(r, linesOf(r)).geometry,f.geometry);
  assert.equal(r.properties.rawProperties,undefined);
  assert.deepEqual(r.properties.quality,f.properties.quality);
  assert.equal(r.properties.characteristics, f.properties.characteristics);
});

test('tile re-entry, layer order, delta resets, closed status, edge clipping and wrapped longitudes', () => {
  // Tile 8/255/128 covers [178.59375,180] and has a quarter-tile gutter.
  const grid = new DocTiles('tracks', [
    row([[178,-.4],[179,-.4],[179,-2.4],[179.9,-2.4],[179.9,-.8],[-179,-.8]],'Z'),
    row([[179,-.2],[-179,-.2]],'Āta'),
    row([[178.99,-.4],[178.99,-.4]],'Zero'),
    row([[178.98,-.1],[179.1,-.3]],'A'),
  ]);
  const tile = () => grid.tile(8,255,128);
  const bits = tile();
  const l = decode(bits).layers['doc-tracks'];
  assert.equal(l.length,3);
  assert.equal(l.extent,8192);
  assert.deepEqual([0,1,2].map(i=>l.feature(i).properties.name), ['A','Z','Āta']);
  const f = l.feature(1), lines = f.loadGeometry();
  assert.equal(f.properties.closed,true);
  assert.equal(f.properties.class,'route');
  assert.equal(lines.length,2);
  assert.equal(lines[0][0].x,-2048);
  assert.equal(lines[0].at(-1)?.y,10240);
  assert.equal(lines[1][0].y,10240);
  assert.equal(lines[1].at(-1)?.x,10240);
  assert.equal(decode(grid.tile(8,0,128)).layers['doc-tracks'].length,2);
  assert.equal(grid.tile(8,127,128).byteLength,0);
  const copy = structuredClone(bits,{transfer:[bits]});
  assert.equal(bits.byteLength,0);
  assert.deepEqual(tile(),copy);
  assert.throws(() => grid.tile(8,256,128));
  assert.throws(() => grid.tile(8,0,1.1));
  assert.throws(() => grid.tile(15,1,1));
});

test('hut feature has an exact point and its public attributes', () => {
  const hut: DocFeature = { type:'Feature', id:'doc:123', properties:{
    kind:'huts', assetId:'123', name:'Pūkeko Hut', characteristics:{}, rawProperties:{SubObjectType:'Bivouac',extra:'unused'}},
    geometry:{ type:'Point', coordinates:[0,0] } };
  const h = listed(hut,'huts');
  assert.deepEqual(h.properties.rawProperties,{SubObjectType:'Bivouac'});
  const grid = new DocTiles('huts',[h]);
  const l = decode(grid.tile(12,2048,2048)).layers['doc-huts'];
  assert.equal(l.length,1);
  const f = l.feature(0);
  assert.equal(f.type,1);
  assert.deepEqual({...f.properties},{assetId:'123',name:'Pūkeko Hut'});
  const p = f.loadGeometry()[0][0];
  assert.equal(p.x,0); assert.equal(p.y,0);
});

test('verified collection batches preserve order, UTF-8 and feature boundaries, with a general JSON fallback', async () => {
  const many = Array.from({length:80},(_,id) => ({ geometry:null, id,
    name:'Whānau 💧 注 " } , { '.repeat(1500), type:'Feature' }));
  const sources = [
    {features:many,type:'FeatureCollection'},
    {type:'FeatureCollection',features:many.map(({type,...f}) => ({type,...f}))},
    {name:'old file',type:'FeatureCollection',features:many},
    {features:many.map(row => ({...row,sections:[{id:1},{geometry:2}]})),type:'FeatureCollection'},
  ];
  for (const source of sources) {
    const data = new TextEncoder().encode(JSON.stringify(source)+'\r\n');
    assert.ok(data.length > 1_500_000);
    const actual = await readFeatures(data.buffer,80,f=>f);
    assert.deepEqual(actual,source.features);
  }
  await assert.rejects(readFeatures(new TextEncoder().encode('{"features":[').buffer,1,f=>f));
});
