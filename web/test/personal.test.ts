import assert from 'node:assert/strict';
import { test } from 'node:test';
import { bounds, issue, provider, tileURL, validCorners, type Quad, type Tiles } from '../src/custom/model.ts';
import { fitPixels } from '../src/custom/image.ts';

test('four corners must make a convex clockwise map, including rotated views', () => {
  const q: Quad = [[171,-37],[172,-38],[171,-39],[170,-38]];
  assert.ok(validCorners(q));
  assert.ok(validCorners([q[2],q[3],q[0],q[1]]));
  assert.deepEqual(bounds(q),[170,-39,172,-37]);
  assert.equal(validCorners([q[0],q[2],q[1],q[3]]),false);
  assert.equal(validCorners([q[0],q[1],q[1],q[3]]),false);
  assert.equal(validCorners([q[0],q[1],[171,-37.1],q[3]]),false);
  assert.equal(validCorners([[179,0],[-179,0],[-179,-1],[179,-1]]),false);
  assert.equal(validCorners([[178,90],q[1],q[2],q[3]]),false);
});

test('tile requests expand only a complete XYZ template at a fixed secure host', () => {
  const suffix = '/{z}/{x}/{y}.webp';
  const url = 'https://tiles.example.test'+suffix+'?a=3';
  assert.equal(provider(url),'tiles.example.test');
  assert.equal(tileURL(url,13,18,200),'https://tiles.example.test/13/18/200.webp?a=3');
  assert.equal(provider('https://other.test/layer?x={x}&z={z}&y={y}'),'other.test');
  for (const raw of ['http://tiles.test'+suffix,'https://a:b@tiles.test'+suffix,'https://{x}.test/{y}/{z}',
    'file://map'+suffix, 'https://host/tiles/{z}/{x}','https://host/'+suffix+'?x={x}',url+'#abc',url+'\\x',url+' {y}'])
    assert.equal(provider(raw),undefined);
  const base: Tiles = {id:'a',kind:'tiles',created:1,updated:0,name:'Test',url,opacity:0.8,visible:true,credit:'',min:1,max:18};
  assert.equal(issue(base),undefined);
  assert.ok(issue({...base,max:0}));
  assert.ok(issue({...base,min:-1}));
  assert.ok(issue({...base,max:1.75}));
  assert.ok(issue({...base,opacity:NaN}));
});

test('decode budget caps dimensions and pixels while retaining aspect ratio', () => {
  assert.deepEqual(fitPixels(490,240),{width:490,height:240});
  for (const [x,y] of [[4000,3000],[6000,8000],[6800,1050],[500,3800]]) {
    const {width,height} = fitPixels(x,y);
    assert.ok(width<=3072 && height<=3072);
    assert.ok(width*height<=6005000);
    assert.ok(Math.abs(width/height-x/y)<0.01);
  }
  assert.throws(()=>fitPixels(9000,6000));
  assert.throws(()=>fitPixels(500,0));
});
