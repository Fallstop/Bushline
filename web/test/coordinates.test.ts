import assert from 'node:assert/strict';
import { test } from 'node:test';
import { distance, formatLatLon, formatNztm, parseCoordinates, toNztm, type LngLat } from '../src/lib/geo.ts';

const at: LngLat = [174.78,-41.29];
test('pasted pins, N/S and E/W, grid coordinates and map URIs agree', () => {
  const [e,n] = toNztm(at).map(Math.round);
  for (const s of [
    '-41.29, 174.78', '174.78 -41.29', '−41.29°; 174.78°', '41.29S 174.78E', '-41.29 S,174.78 E',
    'E 174.78 S 41.29', '174°46′48″E 41°17′24″S', 'S41° 17.4′ E174° 46.8′', '-41° 17.4, 174° 46.8',
    'https://example.test/#map=13.5/-41.29/174.78', 'https://example.test/?q=-41.29%2C174.78',
    'https://example.test/?mlat=-41.29&mlon=174.78', 'geo:0,0?q=-41.29,174.78(Label)', 'geo:-41.29,174.78,5;u=10',
    formatLatLon(at), formatNztm(toNztm(at)), `NZTM2000 E${e}, N${n}`, `${n}N ${e}E`, `${e} ${n}`,
  ]) {
    const p = parseCoordinates(s);
    assert.ok(p, s);
    assert.ok(distance(p, at) < 1, s + ' parsed as ' + p);
  }
  assert.deepEqual(parseCoordinates('43.9537S 176.559W'), [-176.559,-43.9537]);
});

test('reject contradictory signs, bad grid labels, invalid angles and unrelated text', () => {
  for (const s of ['Mt 44 173', '41.29 -200', '0 0', 'geo:banana', 'https://example.test/41/173',
    '41.29 S, -174.78 E', '41°60′S 174.78E', '41.5° 17′S 174.78E', '41°12′60″S 174.78E',
    'NZTM 1748735N 5427916E', '9000000 6722222', 'S41.29 N174.78', 'E174.78° S41.29° trail',
    '174.78', '9'.repeat(10000), 'geo:0,0?q=Lake%20Wairarapa',
  ]) assert.equal(parseCoordinates(s), null, s);
});
