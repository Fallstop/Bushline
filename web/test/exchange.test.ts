import assert from 'node:assert/strict';
import { test } from 'node:test';
import { crc32, inflateRawSync } from 'node:zlib';
import { exportArchive } from '../src/planner/gpxArchive.ts';
import { readGpx, readGpxFiles } from '../src/planner/gpxReader.ts';
import { writeGpx } from '../src/planner/gpx.ts';
import { direct, summary, type Place, type Track } from '../src/planner/model.ts';
import { pack, unpack } from '../src/planner/library.ts';
import { applyEdit, type History } from '../src/planner/edits.ts';

const point = { at: [174.79,-41.2] as [number,number], ele: -2.25, time: '2025-04-03T10:12:13Z' };
const pin: Place = { id: 'one', name: 'A & B <hut> "Ō"', type: 'place', point, updated: 1, note: 'Whānau & friends\nWatch the <gate>.' };
const track: Track = { id: 'two', name: 'Whanganui > Taupō', type: 'route', updated: 42, follow: false,
  points: [{ ...point, name: 'School & hall' }, { at: [174.81,-41.23], name: 'Cafe' }],
  legs: [direct(point.at, [174.8,-41.21]), direct([174.8,-41.21], [174.81,-41.23])] };
const parse = (s: string) => readGpx(new Blob([s]), 'Trip.gpx');

test('GPX waypoint preserves coordinates, name, notes, timestamp and elevation', async () => {
  const blob = writeGpx(pin);
  assert.match(await blob.text(), /A &amp; B &lt;hut&gt;/);
  const { items, skipped } = await readGpx(blob, 'file.gpx');
  assert.equal(items.length, 1);
  assert.equal(skipped, 0);
  const item = items[0] as Place;
  assert.equal(item.type, 'place');
  assert.equal(item.name, pin.name);
  assert.equal(item.note, pin.note);
  assert.deepEqual(item.point, pin.point);
});

test('numbered Bushline route points stay with their line across GPX exchange', async () => {
  const { items } = await readGpx(writeGpx(track), 'file.gpx');
  assert.equal(items.length, 1);
  const item = items[0] as Track;
  assert.equal(item.type, 'route');
  assert.equal(item.name, track.name);
  assert.deepEqual(item.points, track.points);
  assert.equal(item.legs[0].runs[0].line.length, 3);
  assert.equal(summary(item.legs).metres, summary(track.legs).metres);
  assert.equal(summary(item.legs).straight, summary(track.legs).metres);
});

test('Bushline warning types survive GPX exchange without introducing breaks or extra stops', async () => {
  const types = ['', '', 'Bushline straight', '', 'Bushline closed route', 'Bushline ferry', 'Bushline line'];
  const pts = types.map((type, i) => `<trkpt lat="-40" lon="${170+i/10}"><ele>${100+i}</ele><time>2026-01-05T12:00:0${i}Z</time>${type && '<type>'+type+'</type>'}</trkpt>`);
  const raw = `<gpx creator="Bushline"><trk><trkseg>${pts.join('')}</trkseg><trkseg>${pts[0]+pts[1]}</trkseg></trk></gpx>`;
  const [item] = (await parse(raw)).items as Track[];
  const runs = item.legs[0].runs;
  assert.deepEqual(runs.map(r => r.kind),['imported','straight','route','ferry','imported','imported']);
  assert.deepEqual(runs.map(r => !!r.breakBefore),[false,false,false,false,false,true]);
  assert.equal(runs[2].closed,true);
  assert.equal(item.points.length,4);
  assert.equal(summary(item.legs).climb,7);
  assert.equal(runs[1].time?.[1],'2026-01-05T12:00:02Z');
  const after = await writeGpx(item).text();
  assert.equal(after.match(/<trkseg>/g)?.length,2);
  assert.equal(after.match(/<trkpt /g)?.length,9);
  assert.deepEqual(((await parse(after)).items[0] as Track).legs,item.legs);
  const [other] = (await parse(raw.replace('Bushline','Other'))).items as Track[];
  assert.equal(other.legs[0].runs.length,2);
  assert.equal(summary(other.legs).straight,0);
});

test('invalid points and explicit GPX breaks never create connecting legs or ascent', async () => {
  const p = (lon: number, z: number) => `<trkpt lat="-41.26" lon="${lon}"><ele>${z}</ele><time>2025-03-04T12:02:09+01:00</time></trkpt>`;
  const a = p(174,23) + p(174.01,27), b = p(168,900) + p(168.01,900), c = p(169,22) + p(169.01,20);
  const source = `<gpx><trk><name>Trip</name><trkseg>${a}<trkpt lat="0" lon="0"/>${b}</trkseg><trkseg>${c}</trkseg></trk></gpx>`;
  const { items, skipped } = await parse(source);
  assert.equal(skipped, 1);
  const first = items[0] as Track;
  const next = (await readGpx(writeGpx(first), 'b.gpx')).items[0] as Track;
  assert.deepEqual(next.legs, first.legs);
  assert.equal(next.legs[0].runs.length, 3);
  const stats = summary(next.legs);
  assert.ok(stats.metres < 3000);
  assert.deepEqual([stats.climb, stats.descent], [4,2]);
});

test('GPX namespaces, comments, CData, routes and waypoint-only files', async () => {
  const { items } = await parse('<p:gpx xmlns:p="urn:gpx"><p:rte><p:name><![CDATA[Hut & back]]></p:name><p:rtept lat="-40" lon="171"/><p:rtept lat="-40.5" lon="171"/></p:rte><p:wpt lat="-45" lon="172"><p:cmt>Water</p:cmt></p:wpt></p:gpx>');
  assert.equal(items.length, 2);
  assert.equal(items[0].name, 'Hut & back');
  assert.equal((items[1] as Place).note, 'Water');
});

test('malformed or oversized imports reject without a partial result', async () => {
  for (const xml of [
    '<gpx><trk></gpx>', '<other/>', '<gpx/>', '<gpx><wpt lat="nan" lon="171"/></gpx>',
    '<!DOCTYPE gpx><gpx><wpt lat="-41" lon="170"/></gpx>',
    '<gpx><name>' + 'a'.repeat(4001) + '</name></gpx>',
    '<gpx>' + '<rte/>'.repeat(201) + '</gpx>', '<gpx>' + '<wpt lat="-42" lon="173"/>'.repeat(5001) + '</gpx>',
    '<gpx>' + '<a>'.repeat(64) + '</a>'.repeat(64) + '</gpx>',
  ]) await assert.rejects(parse(xml));
  await assert.rejects(readGpx({ size: 26 * 1024 * 1024 } as Blob, 'test.gpx'), /25 MiB/);
});

test('library opens both plain and gzipped lines and refuses missing geometry', async () => {
  assert.deepEqual(await unpack(await pack(track)), track);
  const big = { ...track, legs: Array(500).fill(track.legs[0]) };
  const blob = await pack(big);
  assert.equal(blob.type, 'application/gzip');
  assert.ok(blob.size * 8 < JSON.stringify(big).length);
  assert.deepEqual(await unpack(blob), big);
  await assert.rejects(unpack(new Blob(['{"type":"route"}'])));
});

test('edits move names with points, undo insertion and bound the history', () => {
  let state: History = { past: [], future: [], points: track.points };
  const rev = applyEdit(state, { op: 'reverse' });
  assert.equal(rev.points[0].name, 'Cafe');
  const loop = applyEdit(rev, { op: 'loop' });
  assert.equal(loop.points[2].name, 'Cafe');
  const mid = { at: [174.8, -41.21] as [number,number], name: 'Midpoint' };
  const inserted = applyEdit(loop, { op: 'put', point: mid }, { mode: 'insert', index: 0 });
  assert.deepEqual(inserted.points, [loop.points[0], mid, loop.points[1], loop.points[2]]);
  const moved = applyEdit(inserted, { op: 'put', point: { at: [174,-40] } }, { mode: 'move', index: 1 });
  assert.equal(moved.points[1].name, undefined);
  assert.deepEqual(applyEdit(moved, { op: 'undo' }).points, inserted.points);
  assert.deepEqual(applyEdit(applyEdit(inserted, { op: 'undo' }), { op: 'redo' }).points, inserted.points);
  for (let i = 0; i < 500; i++) state = applyEdit(state, { op: 'reverse' });
  assert.equal(state.past.length, 64);
});

test('per-leg choices split, move, reverse and restore with the approach point', () => {
  const a = { at: [173, -41] as [number, number] };
  const c = { at: [173.5, -41] as [number, number] };
  const d = { at: [173.6, -41] as [number, number] };
  const base: History = { points: [a,c,d], past: [], future: [] };
  const direct = applyEdit(base, { op: 'approach', index: 1, follow: false });
  const named = applyEdit(direct, { op: 'name', index: 1, name: '  Saddle  ' });
  assert.equal(named.points[1].name, 'Saddle');
  const mid = { at: [173.25, -41] as [number, number] };
  const split = applyEdit(named, { op: 'put', point: mid }, { mode: 'insert', index: 0 });
  assert.deepEqual(split.points.map((p) => p.followIn), [undefined, false, false, undefined]);
  const rev = applyEdit(split, { op: 'reverse' });
  assert.deepEqual(rev.points.map((p) => p.followIn), [undefined, undefined, false, false]);
  assert.deepEqual(applyEdit(rev, { op: 'undo' }).points, split.points);
  assert.deepEqual(applyEdit(rev, { op: 'reverse' }).points, split.points);
  assert.equal(applyEdit(split, { op: 'remove', index: 0 }).points[0].followIn, undefined);
  assert.equal(applyEdit(named, { op: 'approach', index: 1 }).points[1].followIn, undefined);
  assert.equal(applyEdit(base, { op: 'approach', index: 0, follow: true }), base);
  assert.deepEqual(applyEdit(direct, { op: 'put', point: mid }, { mode: 'move', index: 1 }).points[1],
    { ...mid, followIn: false });
});

test('ZIP has independently readable entries for duplicate titles, a walk and 501 places', async () => {
  const one = {...track,name:'../../Hūnua 🥾'}, two = {...one,id:'t2'};
  const walk: Track = {...one,id:'w',walk:{started:1,ended:5,activeMs:4,fixes:3,segments:1}};
  const rows = [one,two,walk,...Array.from({length:501},(_,i)=>({...pin,id:'p'+i}))];
  const opened: string[] = [], done: number[] = [];
  const archive = await exportArchive(rows,async id => {
    opened.push(id);
    return [one,two,walk].find(item => item.id === id)!;
  },n => done.push(n));
  assert.equal(archive.type,'application/zip');
  assert.deepEqual(opened,[one.id,two.id,walk.id]);
  assert.deepEqual(done,[1,2,3,4,5]);
  const bytes = Buffer.from(await archive.arrayBuffer());
  const end = bytes.length-22;
  assert.equal(bytes.readUInt32LE(end),0x06054b50);
  assert.equal(bytes.readUInt16LE(end+10),5);
  let at = bytes.readUInt32LE(end+16);
  const files: File[] = [];
  for (let n = 0; n < 5; n++) {
    assert.equal(bytes.readUInt32LE(at),0x02014b50);
    assert.equal(bytes.readUInt16LE(at+8),0x800);
    const chars = bytes.readUInt16LE(at+28);
    const title = bytes.toString('utf8',at+46,at+46+chars);
    const offset = bytes.readUInt32LE(at+42);
    assert.equal(bytes.readUInt32LE(offset),0x04034b50);
    assert.equal(bytes.toString('utf8',offset+30,offset+30+chars),title);
    const start = offset+30+chars;
    const body = inflateRawSync(bytes.subarray(start,start+bytes.readUInt32LE(at+20)));
    assert.equal(body.length,bytes.readUInt32LE(at+24));
    assert.equal(crc32(body),bytes.readUInt32LE(at+16));
    files.push(new File([body],title));
    at += 46 + chars;
  }
  assert.equal(at,end);
  assert.deepEqual(files.map(f=>f.name),['Route-001-Hūnua.gpx','Route-002-Hūnua.gpx','Walk-001-Hūnua.gpx','Places-001.gpx','Places-002.gpx']);
  const result = await readGpxFiles(files);
  assert.equal(result.items.length,504);
  assert.equal(result.skipped,0);
  assert.equal((result.items[0] as Track).points[0].name,'School & hall');
  assert.equal((result.items.at(-1) as Place).note,pin.note);
  assert.equal(new Set(result.items.map(i=>i.id)).size,504);
});

test('a changed shape, empty ZIP or failed batch cannot look like a complete transfer', async () => {
  await assert.rejects(()=>exportArchive([],async()=>track,()=>{}),/Nothing/);
  await assert.rejects(()=>exportArchive([track],async()=>({...track, updated:43}),()=>{}),/Library changed/);
  const file = new File([writeGpx(pin)],'pin.gpx');
  await assert.rejects(()=>readGpxFiles([file,new File(['<x/>'],'broken.gpx')]),/broken\.gpx/);
  await assert.rejects(()=>readGpxFiles(Array(21).fill(file)),/20 GPX/);
  await assert.rejects(()=>readGpxFiles([new File([],'Bushline GPX.zip')]),/Unzip/);
});

test('timed isolated fixes from a Bushline recording become places and add no track distance', async () => {
  const stamp = '2026-06-05T02:10:00Z';
  const a = '<trkseg><trkpt lat="-42" lon="174"><time>' + stamp + '</time></trkpt></trkseg>';
  const b = '<trkseg><trkpt lat="-42" lon="175"/><trkpt lat="-41.999" lon="175"/></trkseg>';
  const {items, skipped} = await parse('<gpx creator="Bushline"><trk><name>Morning</name>' + a+b+a + '</trk></gpx>');
  assert.equal(skipped,0);
  assert.equal(items.length,3);
  const pins = items.filter(i=>i.type === 'place');
  assert.deepEqual(pins.map(i=>i.point.time),[stamp,stamp]);
  assert.equal(pins[1].name,'Morning · Fix 2');
  assert.ok(summary(items.find(i=>i.type === 'route')!.legs).metres < 120);
});

test('the 100,000-point track limit leaves room for the route’s own controls', async () => {
  const prefix = '<gpx creator="Bushline"><wpt lat="-41" lon="174"><name>Start</name><type>Route point</type></wpt>' +
    '<wpt lat="-41" lon="174.1"><name>End</name><type>Route point</type></wpt><trk><trkseg>';
  const pair = '<trkpt lat="-41" lon="174"/><trkpt lat="-41" lon="174.1"/>';
  const full = prefix + pair.repeat(50_000);
  const end = '</trkseg></trk></gpx>';
  const {items} = await parse(full + end);
  assert.equal(items.length,1);
  const route = items[0] as Track;
  assert.equal(route.legs[0].runs[0].line.length,100_000);
  assert.deepEqual(route.points.map(p=>p.name),['Start','End']);
  await assert.rejects(parse(full + pair + end),/100,000/);
});
