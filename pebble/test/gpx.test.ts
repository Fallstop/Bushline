import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readGpx, writeGpx } from '../common/phone/gpx.ts';
import { plain, shorten } from '../common/phone/plain.ts';

const gpx = (inside: string) => `<gpx version="1.1" creator="x">${inside}</gpx>`;
const at = (lat: number, lon: number, inside = '') => `<trkpt lat="${lat}" lon="${lon}">${inside}</trkpt>`;

test('a track with heights, waypoints and two segments', () => {
  const file = readGpx(`\ufeff<?xml version="1.0"?>
    <!DOCTYPE gpx><gpx xmlns="http://www.topografix.com/GPX/1/1"><metadata><name>Trip</name><author><name>Someone</name></author></metadata>
    <wpt lat="-41.5" lon="175.5"><ele>12.5</ele><name>Hut &amp; camp</name><link href="x"><text>t</text><type>image/png</type></link></wpt>
    <trk><name>Day  1</name><trkseg>${at(-41, 175, '<ele>10</ele><time>2026-01-01T00:00:00Z</time>')}${at(-41.1, 175)}</trkseg>
    <trkseg></trkseg><trkseg>${at(-41.2, 175, '<ele/>')}${at(-41.3, 175, '<ele>nan</ele>')}</trkseg></trk></gpx>`);
  assert.deepEqual(file, {
    name: 'Trip',
    places: [{ at: [175.5, -41.5], height: 12.5, name: 'Hut & camp' }],
    lines: [{ name: 'Day 1', breaks: [2], points: [
      { at: [175, -41], height: 10 }, { at: [175, -41.1], height: null }, { at: [175, -41.2], height: null }, { at: [175, -41.3], height: null }] }],
  });
});

test('prefixes, single quotes, attributes in any order, CDATA, entities and comments', () => {
  const { lines } = readGpx(`<g:gpx xmlns:g="u"><g:rte><!-- <name>no</name> --><g:name><![CDATA[Tama & <Iti>]]> &#257;&#x113;&quot;&nope;</g:name>
    <g:rtept
      a='>' lon = '175'
      lat='-41'/><g:rtept desc="1 > 0 'x" lat=" -42 " lon="175.5"></g:rtept></g:rte></g:gpx>`);
  assert.equal(lines[0].name, 'Tama & <Iti> āē"&nope;');
  assert.deepEqual(lines[0].points.map((p) => p.at), [[175, -41], [175.5, -42]]);
});

test('names keep to what the watch can draw', () => {
  const { lines } = readGpx(gpx(`<rte><name>Kepler – “Day\u00a01”… O\u0304ta\u0304ki\u0304 1&#8722;2</name>${at(-41, 175)}${at(-41.1, 175)}</rte>`));
  assert.equal(lines[0].name, 'Kepler - "Day 1"... Ōtākī 1-2');
  assert.deepEqual(['Čáslav → Großer Weg', '东京 trail 🏔', '路线'].map(plain), ['Caslav - Grosser Weg', 'trail', '']);
});

test('extensions are passed over, but for the way Garmin works out between two route points', () => {
  const { lines } = readGpx(gpx(`<rte><name>R</name><extensions><x:name>no</x:name></extensions>
    <rtept lat="-41" lon="175"><ele>5</ele><extensions><gpxx:RoutePointExtension><gpxx:rtept lat="1" lon="1"><ele>9</ele></gpxx:rtept>
      <gpxx:rpt lat="-41.2" lon="175"><gpxx:Subclass>0</gpxx:Subclass></gpxx:rpt><gpxx:rpt/><gpxx:rpt lat="-41.4" lon="175"/></gpxx:RoutePointExtension></extensions></rtept>
    <rtept lat="-42" lon="175"/></rte>`));
  assert.deepEqual(lines, [{ name: 'R', breaks: [], points: [[-41, 5], [-41.2, null], [-41.4, null], [-42, null]].map(([lat, height]) => ({ at: [175, lat], height })) }]);
});

test('a bad point leaves a gap', () => {
  const { lines } = readGpx(gpx(`<trk><trkseg>${at(-41, 175)}${at(-41.1, 175)}<trkpt lat="x" lon="175"/><trkpt lon="1"/><trkpt lat=" " lon="175"/>${at(0, 0)}${at(-91, 175)}${at(-41.2, 175)}</trkseg></trk>`));
  assert.equal(lines[0].points.length, 3);
  assert.deepEqual(lines[0].breaks, [2]);
});

test('Bushline\'s own numbered route points are not places', () => {
  const point = (name: string) => `<wpt lat="-41" lon="175"><name>${name}</name><type>Route point</type></wpt>`;
  assert.deepEqual(readGpx(gpx(point('1') + point('Powell Hut') + '<wpt lat="-41" lon="175"><name>7</name></wpt>')).places.map((p) => p.name), ['Powell Hut', '7']);
});

test('a file cut short keeps what came', () => {
  const whole = gpx(`<trk><name>T</name><trkseg>${at(-41, 175)}${at(-41.1, 175)}${at(-41.2, 175.25)}</trkseg></trk>`);
  for (let end = whole.indexOf('<trkpt lat="-41.2'); end < whole.length; end++) {
    const { points } = readGpx(whole.slice(0, end)).lines[0];
    assert.ok(points.length === 2 || (points.length === 3 && points[2].at[0] === 175.25), String(end));
  }
});

test('says what is wrong', () => {
  assert.throws(() => readGpx('<html><body>Sign in</body></html>'), /not a GPX file/);
  assert.throws(() => readGpx(''), /not a GPX file/);
  assert.throws(() => readGpx(gpx('')), /no track/);
  assert.throws(() => readGpx(gpx(`<trk><trkseg>${at(-41, 175)}</trkseg></trk>`)), /no track/);
});

test('100,000 points, and no more', () => {
  const points = Array.from({ length: 100000 }, (_, i) => at(-41 - i / 1e6, 175, `<ele>${i % 1000}</ele><time>2026-01-01T00:00:00Z</time>`)).join('\n');
  const started = performance.now(), { lines } = readGpx(gpx(`<trk><trkseg>${points}</trkseg></trk>`));
  assert.equal(lines[0].points.length, 100000);
  assert.ok(performance.now() - started < 3000);
  assert.throws(() => readGpx(gpx(`<trk><trkseg>${points}${at(-41, 175)}</trkseg></trk>`)), /over 100,000/);
});

test('damaged markup never hangs', () => {
  const piece = '<trkpt lat="-41 lon="175"><ele>"<<!--';
  for (const text of [piece, '<a b="', "<a b='", '<![CDATA[', '<!--', '<gpx ', '</', '<', '<>', '< >'])
    try { readGpx('<gpx>' + text.repeat(2000)); } catch (error) { assert.match(String(error), /GPX/); }
});

test('a recorded walk reads back', () => {
  const fixes = [
    { at: [175.123456, -41.5] as [number, number], height: 812.34, time: Date.UTC(2026, 11, 28, 1, 2, 3) },
    { at: [175.2, -41.6] as [number, number], height: null, time: null },
    { at: [175.3, -41.7] as [number, number], height: 0, time: null },
  ];
  const text = writeGpx('Kā <Tama> & "co"', fixes, [2]);
  assert.match(text, /<trkpt lat="-41.500000" lon="175.123456"><ele>812.3<\/ele><time>2026-12-28T01:02:03.000Z<\/time><\/trkpt>/);
  const { lines } = readGpx(text);
  assert.equal(lines[0].name, 'Kā <Tama> & "co"');
  assert.deepEqual(lines[0].breaks, [2]);
  assert.deepEqual(lines[0].points.map((p) => p.height), [812.3, null, 0]);
});

test('a name too long for the watch loses its brackets, and then whole words', () => {
  const said = ['Avalanche Creek Shelter Campsite', 'Kapowairua (Spirits Bay) Campsite', 'Windy Canyon Track to the Hirakimata', 'Ōtamatea', 'Whakapapa-Whakapapanui-Ruapehu'];
  assert.deepEqual(said.map((name) => shorten(name, 30)), ['Avalanche Creek Shelter', 'Kapowairua Campsite', 'Windy Canyon Track', 'Ōtamatea', said[4]]);
});
