import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fill, samples, parts, recorded, surveyOf, totals, walkingTime, type Profile } from '../src/planner/terrain.ts';
import { fillSea, terrainMetres } from '../src/lib/terrainPixels.ts';
import { direct, type Leg } from '../src/planner/model.ts';
import type { LngLat } from '../src/lib/geo.ts';

const a: LngLat = [174.7,-41.17], b: LngLat = [174.71,-41.18], c: LngLat = [174.8,-41.23];
test('terrain sample intervals are at most one pixel and break at gaps', () => {
  const last = direct(b,c);
  assert.equal(parts([direct(a,b),last]).length, 1);
  last.runs[0].breakBefore = true;
  const p = samples(parts([direct(a,b),last]), 13, 512, 2026);
  assert.deepEqual([p.longitude[0],p.latitude[0]],a);
  assert.deepEqual([p.longitude.at(-1),p.latitude.at(-1)],c);
  const middle = p.start.indexOf(1,1);
  assert.ok(middle > 0);
  assert.equal(p.metres[middle-1],p.metres[middle]);
  for (let i = 1; i < p.metres.length; i++) assert.ok(p.metres[i]-p.metres[i-1] < 7.2);
  assert.throws(() => samples([[a,b]],13,512,2040));
  assert.throws(() => samples([[a,[-176,-44]]],13,512,2026));
});

test('four tile corners have equal weight at the shared edge, missing alpha stays a gap', async () => {
  const p: Profile = { metres: new Float64Array([0,1]), longitude: new Float64Array([0,0]), latitude: new Float64Array([0,0]),
    height: new Float32Array(2), start: new Uint8Array([1,0]) };
  let count = 0;
  const tiles = [[1,134,160,255], [1,134,170,255], [1,134,180,255], [1,134,190,255]];
  const get = async (x: number, y: number) => { count++; return Uint8ClampedArray.from(tiles[y*2+x]); };
  await fill(p,1,1,get);
  assert.equal(count, 4);
  assert.equal(p.height[0],1.5);
  tiles[0][3] = 0;
  await fill(p,1,1,get);
  assert.ok(Number.isNaN(p.height[1]));
  assert.equal(totals(p).complete,false);
});

test('small changes, gaps and separate recording segments do not inflate ascent or time', () => {
  const legs: Leg[] = [{ runs: [
    { kind:'imported', line:[a,b,c,a,b,c], ele:[20,24,25,null,700,710], metres:10 },
    { kind:'imported', line:[a,b,c], ele:[900,890,891], metres:20, breakBefore:true },
  ] }];
  const p = recorded(legs)!;
  const t = totals(p);
  assert.equal(t.ascent,15); assert.equal(t.descent,10);
  assert.equal(t.complete,false);
  assert.equal(walkingTime({ ...t, length:4000, ascent:300, descent:0 }),'1½ h');
  assert.equal(walkingTime({ ...t, length:1, ascent:0, descent:0 }),'15 min');
});

test('mixed survey and mask at a four-way corner, including a gap-only tile', async () => {
  const cells = [0,1,2,3].map(i => ({x: i % 2, y: i >> 1, minzoom: 1, maxzoom: 1, sourceIds: ['topo']}));
  cells[2].sourceIds.push('unknown');
  const survey = surveyOf({ cellZoom: 1, cells }, [{ id: 'topo', verticalDatum: 'NZVD2016' }]);
  assert.deepEqual([...survey.verified], [0,1,3]);
  const p: Profile = { metres: new Float64Array([0,1,2,3]), longitude: new Float64Array([-90,-60,0,90]), latitude: new Float64Array([66,60,0,66]),
    height: new Float32Array(4), start: new Uint8Array([1,0,0,0]) };
  const good = new Uint8ClampedArray(4*4*4);
  for (let i = 0; i < good.length; i+=4) good.set([1,134,180,255],i);
  await fill(p,1,4, async () => good, undefined, survey);
  assert.deepEqual([...p.verified!],[1,1,0,1]);
  assert.equal(totals(p).verified,1);
  const mask = good.slice();
  mask[3] = 254;
  assert.equal(terrainMetres(mask,0),Number.NaN);
  fillSea(mask);
  assert.equal(terrainMetres(mask,0),0);
  assert.equal(terrainMetres(mask,4),2);
  const used = new Set<number>();
  await fill(p,1,4, async (x,y) => x && y ? null : good, undefined, survey, (x,y) => used.add(y*2+x));
  assert.ok(Number.isNaN(p.height[2]));
  assert.deepEqual([...used], [0,1]);
  assert.equal(totals(p).verified,1);
});
