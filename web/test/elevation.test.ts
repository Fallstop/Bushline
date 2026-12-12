import { test } from 'node:test';
import assert from 'node:assert/strict';
import { heightWindow, validateHead } from '../src/offline/elevation.ts';
import { storageBytes, type Area } from '../src/offline/catalog.ts';
import type { LngLat } from '../src/lib/geo.ts';

const taupo = [176.068, -38.69, 176.074, -38.61] as [number,number,number,number];
const nz = [165,-47,179,-34] as typeof taupo;

test('limit elevation lookups and include a pixel either side of a tile edge', () => {
  const tiles = heightWindow('r1',taupo)!;
  assert.ok(tiles.length > 1 && tiles.every(t => t.startsWith('/v1/r/r1/t/elevation/13/')));
  assert.equal(heightWindow('r1',nz),undefined);
  assert.equal(heightWindow('r1/evil',taupo),undefined);
  const edge = heightWindow('r1',[89.999999,-42,90.0000005,-41.9999])!;
  assert.deepEqual([...new Set(edge.map(t => t.split('/').at(-2)))],['6143','6144']);
});

test('a narrow diagonal keeps crossed tiles and skips empty corners of the bounding rectangle', () => {
  const bounds: typeof taupo = [176,-38.72,176.30,-38.50];
  const [w,s,e,n] = bounds;
  const line: LngLat[] = [[w,s],[w,s+.005],[e,n],[e,n-.005]];
  const box = heightWindow('nz',bounds)!;
  const small = heightWindow('nz',bounds,line)!;
  assert.ok(small.length < box.length/2 && small.every(t => box.includes(t)));
  const kept = new Set(small);
  for (let i=0; i<=100; i++) {
    const lon = w+(e-w)*i/100, lat = s+.0025+(n-s-.005)*i/100;
    const x = Math.floor((lon+180)*8192/360);
    const y = Math.floor((1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)*4096);
    assert.ok(kept.has('/v1/r/nz/t/elevation/13/'+x+'/'+y));
  }
});

test('no-data is explicit, validators are strong and overlapping maps share terrain bytes', () => {
  const url = '/v1/r/nz/t/elevation/13/8103/4845';
  const sha256 = 'a'.repeat(64), etag = '"sha256-'+sha256+'"';
  const head = (tag: string, bytes: number, type = 'image/webp') =>
    new Response(null,{ headers: { etag: tag, 'content-type': type, 'content-length': String(bytes) } });
  const tile = validateHead(url,head(etag,1040));
  assert.deepEqual(tile,{ url,sha256,bytes:1040 });
  assert.equal(validateHead(url,new Response(null,{status:204})).bytes,0);
  assert.throws(() => validateHead(url,head('W/'+etag,420)));
  assert.throws(() => validateHead(url,head(etag,0)));
  assert.throws(() => validateHead(url,head(etag,5*1024*1024)));
  assert.throws(() => validateHead(url,head(etag,200,'text/html')));
  const area: Area = { id:'a',name:'Lake',bounds:taupo,packs:[],bytes:1040,updated:2,complete:true,heights:[tile] };
  assert.equal(storageBytes([area, {...area,id:'b'}]),1040);
});
