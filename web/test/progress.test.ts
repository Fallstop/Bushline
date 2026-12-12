import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { LngLat } from '../src/lib/geo.ts';
import { direct, measure, type Run } from '../src/planner/model.ts';
import { clipCourse, courseLine, courses, nextControl, progress, suggestedCourse, travelled, type Fix, type Progress } from '../src/planner/progress.ts';

const when = 1750000000000;
const metres = 111195.08;
const at = (n: number, e = 0): LngLat => [176 + e / (metres*Math.cos(39*Math.PI/180)), -39+n/metres];
const fix = (n: number, e = 0, seconds = 0, accuracy = 5): Fix =>
  ({ at: at(n, e), time: when + seconds*1000, accuracy });
const run = (line: LngLat[], options: Partial<Run> = {}): Run =>
  ({ kind:'track', metres:measure(line), line, ...options });
const course = (line: LngLat[]) => courses([{runs:[run(line)]}])[0];
const matched = (result: Progress) => {
  assert.equal(result.status,'matched');
  return result.match;
};

test('measure along the line in either direction and retain each path description', () => {
  const [line] = courses([{runs:[run([at(0), at(100)],{name:'Stream'})]},
    {runs:[run([at(100), at(100), at(200)], {kind:'road',closed:true})]},direct(at(200),at(400))]);
  assert.equal(line.points.length,4);
  assert.equal(line.stretches.length,3);
  const match = matched(progress(line,fix(50,6),when));
  assert.equal(match.stretch.name,'Stream');
  assert.ok(Math.abs(match.away-6)<0.02);
  assert.ok(Math.abs(travelled(line,match,false).left-350)<0.001);
  assert.ok(Math.abs(travelled(line,match,true).left-50)<0.001);
  assert.ok(Math.abs(travelled(line,match,true).fraction-0.875)<0.00001);
  assert.equal(matched(progress(line,fix(125),when)).stretch.closed,true);
  assert.equal(matched(progress(line,fix(300),when)).stretch.kind,'straight');
  assert.equal(travelled(line,matched(progress(line,fix(401),when)),false).left,0);
});

test('recording breaks and disconnected legs make separate courses even at coincident ends', () => {
  const lines = courses([{runs:[run([at(0),at(40)]),run([at(40),at(60)],{breakBefore:true}),
    run([at(92)],{breakBefore:true})]},direct(at(100),at(150))]);
  assert.deepEqual(lines.map(l=>Math.round(l.length)),[40,20,50]);
  assert.deepEqual(courses([{runs:[run([at(0),at(0)])]}]),[]);
});

test('short segments produce one match and endpoints shared between blocks are retained', () => {
  const line = course(Array.from({length:512},(_,i)=>at(i)));
  for (const p of [0,1,36,63.8,64,64.3,127,128,194,445,511]) {
    const match = matched(progress(line,fix(p,0,0,45),when));
    assert.ok(Math.abs(match.along-p)<0.001);
  }
});

test('continuity distinguishes nearby branches without accepting jumps or making up a direction', () => {
  const line = course([at(0),at(300),at(300,6),at(100,6)]);
  const near = fix(103,3,2);
  assert.equal(progress(line,near,near.time).status,'ambiguous');
  const anchor = matched(progress(line,fix(90),when));
  const match = matched(progress(line,near,near.time,anchor));
  assert.equal(match.segment,1);
  assert.equal(progress(line,fix(295,0,3),when+3000,match).status,'jump');
  assert.equal(progress(line,fix(108,0,4),when+4000,match).status,'matched');
  assert.equal(progress(line,fix(103,3,123),when+123000,match).status,'ambiguous');
  const reverse = course([at(0),at(300),at(0)]);
  assert.equal(progress(reverse,fix(80),when).status,'ambiguous');
});

test('reject stale, inaccurate and out of sequence fixes and show actual separation when off route', () => {
  const line = course([at(0),at(100)]);
  const anchor = matched(progress(line,fix(30),when));
  for (const bad of [fix(40,0,0,51),fix(40,0,0,-1),fix(NaN),fix(40,Infinity)])
    assert.equal(progress(line,bad,when).status,'poor');
  assert.equal(progress(line,fix(30),when+30001).status,'stale');
  assert.equal(progress(line,fix(30,0,6),when).status,'stale');
  assert.equal(progress(line,fix(30,0,-1),when,anchor).status,'stale');
  const far = progress(line,fix(50,60),when);
  assert.equal(far.status,'off');
  assert.ok(Math.abs(far.away-60)<0.005);
});

test('a date line crossing takes the short way', () => {
  const line = course([[179.999,-44],[-179.999,-44]]);
  const result = matched(progress(line,{at:[-180,-44],time:when,accuracy:6},when));
  assert.ok(Math.abs(result.along-line.length/2)<0.005);
  assert.ok(result.away<0.001);
});

test('a clipped course only matches its chosen stretch and uses the exact source distances', () => {
  const line = course([at(0),at(200),at(800),at(900),at(1100)]);
  const short = clipCourse(line, 300, 875.25);
  assert.equal(short.length, 575.25);
  assert.equal(short.points.length, 3);
  assert.equal(short.points[1], line.points[2]);
  assert.equal(progress(short, fix(200), when).status,'off');
  const hit = matched(progress(short, fix(400), when));
  assert.ok(Math.abs(hit.along - 100)<.01);
  assert.equal(travelled(short, hit, true).left, hit.along);
  const within = clipCourse(line, 304.5, 312);
  assert.equal(within.points.length, 2);
  assert.equal(within.length, 7.5);
  assert.equal(clipCourse(line,0,line.length),line);
  assert.throws(() => clipCourse(line, 0, 0), RangeError);
  assert.throws(() => clipCourse(line, 5, line.length + 1), RangeError);
});

test('no boundary is joined across a gap, reversal or closure', () => {
  const [line, other] = courses([{ runs: [
    run([at(0),at(100)], { closed:true }),
    run([at(100),at(200)], { kind:'straight' }),
    run([at(200),at(300)], { kind:'road' }),
    run([at(300),at(400)], { kind:'track' }),
    run([at(400),at(800)], { breakBefore:true }),
  ] }]);
  const short = clipCourse(line, line.metres[1], line.length);
  assert.equal(short.stretches.length,3);
  assert.equal(short.stretches[0].kind,'straight');
  assert.equal(short.stretches.some(s => s.closed),false);
  const drawn = courseLine(short,true)[0].runs;
  assert.deepEqual(drawn.map(s => s.line), [[at(400),at(300),at(200)],[at(200),at(100)]]);
  assert.deepEqual(short.points,[at(100),at(200),at(300),at(400)]);
  const sections = [line,other];
  assert.deepEqual(suggestedCourse(sections,fix(790),when),{ index:1, reverse:true });
  for (const f of [undefined,fix(790,0,-40),fix(790,0,0,100),fix(-4000)])
    assert.deepEqual(suggestedCourse(sections,f,when),{ index:0, reverse:false });
});

test('interpolate only the short way over the date line', () => {
  const line = course([[179.99,-43],[-179.99,-43]]);
  const half = clipCourse(line,line.length/2,line.length);
  assert.ok(Math.abs(half.points[0][0])>179.99999);
  assert.equal(half.stretches[0].end,1);
});

test('the next named control depends on the visit, direction and trimmed section, including coincident endpoints', () => {
  const route = [0, 100, 0, 100].map((n,i) => ({ at:at(n), name:['Start','Bridge','Return','Finish'][i] }));
  const [line] = courses(route.slice(1).map((p,i) => direct(route[i].at, p.at)), route);
  assert.equal(nextControl(line,false,0)?.name,'Bridge');
  assert.equal(nextControl(line,false,line.metres[1])?.name,'Return');
  assert.equal(nextControl(line,true,0)?.name,'Return');
  assert.equal(nextControl(line,true,105)?.name,'Bridge');
  assert.equal(nextControl(line,true,205)?.name,'Start');
  const cut = clipCourse(line,50,240);
  assert.equal(nextControl(cut,false,0)?.name,'Bridge');
  assert.ok(Math.abs(nextControl(cut,true,5)!.ahead - 35) < 0.01);
  assert.equal(nextControl(cut,false,160),undefined);
  assert.equal(nextControl(cut,true,150),undefined);
});

test('GPX controls consume vertices in order, preserve the last visit and never cross an explicit gap', () => {
  const controls = [0,100,200,100,0].map((n,i) => ({ at:at(n), name:['A','First bridge',undefined,'Second bridge','B'][i] }));
  const [a,b] = courses([{ runs:[run([at(0),at(100),at(200)]),run([at(100),at(0),at(20),at(0)],{ breakBefore:true })] }], controls);
  assert.deepEqual(a.controls.map(c => c.name),['A','First bridge']);
  assert.deepEqual(b.controls.map(c => c.name),['Second bridge','B']);
  assert.equal(nextControl(a,false,110),undefined);
  assert.equal(nextControl(b,true,0)?.name,'Second bridge');
  assert.equal(nextControl(b,false,0)?.ahead, b.length);
  assert.equal(nextControl(b,false,b.length), undefined);
});
