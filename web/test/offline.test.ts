import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pinned, packName, storageBytes, totalBytes, type Area, type Pack } from '../src/offline/catalog.ts';
import { batches, tripBounds, validBounds } from '../src/offline/geometry.ts';
import { distance } from '../src/lib/geo.ts';

const pack: Pack = {
  slot: 'current', pointer: { url: '/topo/test.tpk', bytes: 4_000_000 },
  ranges: [[0,1000],[2030,1010],[1000,1000],[3040,1000000],[1003040,88000]],
};
const area: Area = { id:'a', name:'Taupō', bounds:[175,-40,176,-39], bytes: totalBytes([pack]), updated:1, packs:[pack], complete:true };

test('offline requests combine only touching ranges, bounded at one MiB', () => {
  assert.deepEqual(batches(pack).map(({ start, end }) => [start,end]),
    [[0,2000],[2030,1003040],[1003040,1091040]]);
  assert.throws(() => batches({ ...pack, ranges: [[3_999_900,101]] }));
  assert.throws(() => batches({ ...pack, ranges: [[-1,100]] }));
});

test('overlapping offline maps share storage and deleting one keeps the other’s ranges', () => {
  const other: Area = { ...area, id:'b', packs:[{ ...pack,ranges:[[2030,1010],[0,1000],[2000,30]] }] };
  assert.equal(storageBytes([area,other]),area.bytes + 30);
  assert.equal(pinned([area,other],packName(pack.pointer.url)).size,6);
  assert.equal(pinned([other],packName(pack.pointer.url)).size,3);
  assert.equal(pinned([area],'bushline-pack-old.tpk').size,0);
});

test('offline place bounds cover four km, route bounds cover the whole line with a margin', () => {
  const point = tripBounds({ id:'x', type:'place', name:'x', updated:1, note:'', point: { at:[176,-39] } });
  assert.ok(validBounds(point));
  assert.ok(Math.abs(distance([point[0],-39],[point[2],-39])-4000)<16);
  const r = tripBounds({ id:'y',type:'route',name:'y',updated:1,metres:123,bounds:area.bounds });
  assert.ok(r[0]<175 && r[1]<-40 && r[2]>176 && r[3]>-39);
  assert.ok(!validBounds([-180,-45,180,-34]));
});
