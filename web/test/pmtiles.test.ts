import assert from 'node:assert/strict';
import { test } from 'node:test';
import { gzipSync } from 'node:zlib';
import { directory, inflate, locate, readBytes, tileId, type Archive } from '../src/offline/pmtiles.ts';
import { addresses, groupTiles, keyOf, layerBytes, payloads, planLayer, type LayerPlan } from '../src/offline/layers.ts';
import { addingLayers, originalArea, storageBytes, type Area } from '../src/offline/catalog.ts';
import { rangeBatches } from '../src/offline/geometry.ts';
import { parallel } from '../src/offline/elevation.ts';
import type { LayerJson } from '../src/lib/api.ts';

const hash = '0a'.repeat(32);
const signal = new AbortController().signal;
const raw = (...values: number[]) => new Uint8Array(values).buffer;

test('PMTiles Hilbert orientation and large IDs agree with pmtiles 3.7.0 and Android', () => {
  for (const [z,x,y,key] of [[0,0,0,0],[1,0,0,1],[1,0,1,2],[1,1,1,3],[1,1,0,4],[2,3,1,17],
    [12,4017,2559,18083755],[18,257088,163817,74071063104],[18,257097,163806,74071062636]])
    assert.equal(tileId(z,x,y),key);
  for (const [z,x,y] of [[27,0,0],[1,2,0],[2,0,-1],[0,0,0.1]]) assert.throws(() => tileId(z,x,y));
});

test('PMTiles intervals have gaps, contiguous offset codes and repeated payloads', () => {
  const lookup = directory(raw(3, 0,3,1, 2,1,1, 4,3,4, 1,0,1));
  assert.deepEqual(lookup(0), {leaf:false,offset:0,bytes:4});
  assert.deepEqual(lookup(0),lookup(4));
  assert.deepEqual(lookup(0),lookup(1));
  assert.equal(lookup(2),undefined);
  assert.deepEqual(lookup(3),{leaf:false,offset:4,bytes:3});
  assert.equal(lookup(5),undefined);
  assert.equal(directory(raw(0))(0),undefined);
  for (const values of [[], [255], [1,0,1,1,0], [1,0,1,0,1], [1,0,1,2], [0,1],
    [2,0,0,1,1,5,6,1,0], [2,0,3,4,1,5,6,1,0], [1,...Array(9).fill(255),1,1,5,1],
    [1,0,255,255,255,255,127,1,1]]) {
    assert.throws(() => directory(raw(...values)),/invalid/);
  }
});

test('one compressed leaf can serve multiple payloads without fetching them during sizing', async () => {
  const leaf = new Uint8Array(gzipSync(raw(2,0,2,2,1,4,2,1,0)));
  // Use the real compressed length as zlib versions may choose different tokens.
  const main = new Uint8Array(gzipSync(raw(1,0,0,leaf.length,1)));
  const offset = 127+main.length+leaf.length;
  const bytes = new Uint8Array(offset+6);
  const header = new DataView(bytes.buffer);
  bytes.set(new TextEncoder().encode('PMTiles'));
  bytes[7]=3; bytes[97]=2; bytes[98]=1; bytes[99]=5;
  for (const [i,n] of [[8,127],[16,main.length],[40,127+main.length],[48,leaf.length],[56,offset],[64,6]])
    header.setBigUint64(i,BigInt(n),true);
  bytes.set(main,127); bytes.set(leaf,127+main.length);
  let reads = 0;
  const read = async (_:Archive,at:number,n:number) => {
    assert.ok(at+n <= offset);
    ++reads;
    return bytes.slice(at,at+n).buffer;
  };
  const a = {sha256:hash,bytes:bytes.length};
  const plan = await locate(a,[0,1,2,3],false,signal,read);
  assert.deepEqual(plan,[[0,offset,4],[1,offset,4],[2,offset+4,2]]);
  assert.equal(reads,3);
  await assert.rejects(locate(a,[0],true,signal,read));
  header.setBigUint64(64,5n,true);
  await assert.rejects(locate(a,[2],false,signal,read));
  header.setBigUint64(8,0xffffffffffffffffn,true);
  await assert.rejects(locate(a,[0],false,signal,read));
  await assert.rejects(inflate(leaf.buffer,3));
});

test('a quoted range accepts only the immutable archive, exact interval and byte count', async (t) => {
  const a = {sha256:hash,bytes:1000}, etag = '"sha256-'+hash+'"';
  let size = 8, status = 206;
  const headers: Record<string,string> = {etag,'content-length':'8','content-range':'bytes 222-229/1000'};
  const call = t.mock.method(globalThis,'fetch',async (url:string, init:RequestInit) => {
    assert.equal(url,'/v1/o/'+hash+'.pmtiles');
    assert.deepEqual(init.headers,{Range:'bytes=222-229','If-Match':etag});
    return new Response(new Uint8Array(size),{status,headers});
  });
  const get = () => readBytes(a,222,8,signal);
  assert.equal((await get()).byteLength,8);
  for (const [field,bad] of [['etag','other'],['content-range','bytes 222-229/999'],['content-length','7'],['content-encoding','gzip']]) {
    const old = headers[field]; headers[field]=bad;
    await assert.rejects(get());
    if (old) headers[field]=old; else delete headers[field];
  }
  status=200; await assert.rejects(get());
  status=206; size=7; await assert.rejects(get());
  const count = call.mock.callCount();
  for (const [start,n] of [[0,0],[-1,1],[999,2],[NaN,1],[1,0.5]]) await assert.rejects(readBytes(a,start,n,signal));
  assert.equal(call.mock.callCount(),count);
});

const streets = {minzoom:0,maxzoom:14,bushline:{tileSize:512,cellZoom:10,format:'mvt',
  sources:[],overview:{minzoom:0,maxzoom:9,sha256:hash,bytes:5000}}} as unknown as LayerJson;
test('only supported, bounded shapes reach the archive reader', async () => {
  const box = [174.7686902557,-41.28911323,174.80057022,-41.26205772] as [number,number,number,number];
  const selected = addresses('osm',streets,box);
  assert.ok(selected);
  assert.equal(selected.length,42);
  assert.deepEqual(selected[0],[0,0,0]);
  assert.equal(addresses('osm',streets,[166,-47,178,-34]),undefined);
  assert.equal(addresses('aerial',streets,box),undefined);
  assert.equal(addresses('osm',{...streets,maxzoom:27},box),undefined);
  const set = {cellZoom:10,cells:[]};
  assert.throws(() => groupTiles(streets,{...set,cellZoom:11},selected));
  const groups = groupTiles(streets,set,selected);
  assert.equal(groups.length,1);
  const plan = await planLayer('osm','edition',streets,set,selected,signal,async (a,ids,v) => {
    assert.equal(v,true); assert.equal(a.sha256,hash);
    return [[ids[0],500,300]];
  });
  assert.equal(plan.sheets.length,1);
  assert.deepEqual(plan.empty,selected.slice(1).map(t => tileId(...t)));
  assert.equal(layerBytes(payloads([plan])),300);
  await assert.rejects(planLayer('osm','edition',streets,set,selected,signal,async () => []),/No streets/);
});

test('overlapping areas reuse exact archive ranges even when several IDs alias the same tile', () => {
  const layer: LayerPlan = {layer:'osm',release:'a',sheets:[{sha256:hash,bytes:1000,tiles:[[0,500,130],[1,500,130],[3,630,200]]}]};
  const area = {packs:[],layers:[layer]} as unknown as Area;
  assert.equal(storageBytes([area,area]),330);
  const inventory = new Set([keyOf(hash,500,130)]);
  assert.equal(layerBytes(payloads([layer], inventory)),200);
  assert.equal(inventory.size,1);
  const unique = payloads([layer,layer])[0];
  assert.equal(unique.tiles.length,2);
  assert.deepEqual(rangeBatches(unique.tiles.map(([,off,n]) => [off,n]),unique.bytes),
    [{start:500,end:830,pieces:[[500,130],[630,200]]}]);
});

test('a failed download drains pending cache writes before releasing its lock', async () => {
  const events: number[] = [];
  await assert.rejects(parallel([1,2,3,4,5],async (n,signal) => {
    if (n === 1) throw Error('broken');
    await new Promise(resolve => setTimeout(resolve,5));
    assert.ok(signal.aborted);
    events.push(n);
  },signal),/broken/);
  assert.deepEqual(events,[2,3,4]);
});

test('discarding an unfinished extension restores only the original map, even after another resume', () => {
  const layer: LayerPlan = {layer:'osm',release:'a',sheets:[]};
  const original: Area = {id:'a',name:'home',bounds:[171,-41,172,-40],bytes:135,complete:true,
    layers:[layer],packs:[],updated:5};
  const first = addingLayers(original,{...original,complete:false,bytes:150,name:'away',
    layers:[layer,{...layer,layer:'satellite'}]});
  assert.equal(first.before?.bytes,135);
  const resumed = addingLayers(first,{...first,before:undefined,bytes:225,heights:[{url:'a',sha256:hash,bytes:75}]});
  assert.deepEqual(first.before,resumed.before);
  assert.deepEqual(JSON.parse(JSON.stringify({...originalArea(resumed),updated:5})),original);
  assert.equal(originalArea(original),undefined);
});
