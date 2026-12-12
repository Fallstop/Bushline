import assert from 'node:assert/strict';
import { test } from 'node:test';
import { blank, inspect, limit, edit, areaText, measureLoop, type Drawing } from '../src/offline/boundary.ts';
import type { LngLat } from '../src/lib/geo.ts';

const square: LngLat[] = [[174,-41],[174.01,-41],[174.01,-40.99],[174,-40.99]];
const trace = (points: LngLat[]) => points.reduce((d,at) => edit(d,{op:'tap',at}),blank);

test('unclosed Mercator rings reject crossings at the closing edge, repeats and tiny outlines', () => {
  const [a,b,c,d] = square;
  const { area, bounds, problem } = inspect(square);
  assert.deepEqual(bounds,[174,-41,174.01,-40.99]);
  assert.equal(problem, undefined);
  assert.ok(area! > 930000 && area! < 940000);
  assert.ok(inspect([a,b,d,c]).problem?.includes('cross'));
  assert.ok(inspect([a,c,b,d]).problem?.includes('cross'));
  assert.ok(inspect([a,b,c,b,d]).problem);
  assert.ok(inspect([a,b,c,[174.005,-41],d]).problem);
  assert.ok(inspect([a,[174.000001,-41],[174.000001,-40.999999]]).problem);
  assert.ok(inspect([[150,-41],b,c]).problem);
  assert.ok(inspect([a,b]).problem);
  assert.ok(!inspect([a,b,c,[174.005,-40.995],d]).problem);
});

test('a move or insertion changes one corner and keeps undo independent of drag samples', () => {
  const initial = trace(square);
  const at: LngLat = [174.005,-40.995];
  const selected = edit(initial,{op:'select',index:1});
  const moved = edit(edit(selected,{op:'move'}),{op:'tap',at});
  const dragged = edit(initial,{op:'drag',at,index:1});
  assert.deepEqual(moved,dragged);
  const undo = edit(moved,{op:'undo'});
  assert.equal(undo.points,initial.points);
  assert.equal(edit(undo,{op:'redo'}).points,moved.points);
  const inserted = edit(edit(edit(undo,{op:'select',index:1}),{op:'insert'}),{op:'tap',at});
  assert.equal(inserted.points[2],at);
  assert.equal(inserted.future.length,0);
  assert.deepEqual(edit(edit(inserted,{op:'select',index:2}),{op:'remove'}).points,square);
  assert.equal(edit(inserted,{op:'tap',at}),inserted);
  assert.equal(edit(edit(inserted,{op:'clear'}),{op:'undo'}).points,inserted.points);
});

test('bounded history and corner count', () => {
  let drawing: Drawing = blank;
  for (let i=0; i<100; i++) drawing = edit(drawing,{op:'tap',at:[173+i/100,-42]});
  assert.equal(drawing.points.length,limit);
  drawing = edit(drawing,{op:'drag',index:0,at:[176,-42]});
  assert.equal(drawing.past.length,limit);
});

test('ruler measures the surface of a latitude band independently of winding or archive extent', () => {
  const rad = Math.PI/180;
  for (const [lat, step] of [[-41,.00003],[-47,2],[0,.1],[56,6]]) {
    const ring: LngLat[] = [[170,lat],[170+step,lat],[170+step,lat+step],[170,lat+step]];
    const expected = 6371008.8 ** 2 * step * rad * (Math.sin((lat+step)*rad) - Math.sin(lat*rad));
    for (const outline of [ring, ring.slice().reverse()]) {
      const result = measureLoop(outline);
      assert.equal(result.problem, undefined);
      assert.ok(Math.abs(result.area! / expected - 1) < 1e-8);
      assert.equal(result.canDownload, lat < 0);
    }
  }
  assert.ok(!measureLoop([square[0],square[2],square[1],square[3]]).area);
  assert.ok(measureLoop([[179,-41],[-179,-41],[179,-42]]).problem?.includes('date line'));
  assert.equal(areaText(71.3), '71 m²');
  assert.equal(areaText(184532), '18.5 ha');
  assert.equal(areaText(1245100), '1.2 km²');
});
