import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fromNztm, gridReference, inside, sheet, toNztm, type LngLat } from '../common/phone/geo.ts';

test('NZTM agrees with PROJ, there and back', () => {
  const known: [LngLat, number, number][] = [
    [[174.7762, -41.2865], 1748735.553, 5427916.479],
    [[166.5, -46.0], 1096728.103, 4885373.764],
    [[178.5, -37.7], 2085034.731, 5813208.537],
    [[173, -34.4], 1600000, 6193491.369],
  ];
  for (const [at, east, north] of known) {
    const [e, n] = toNztm(at), back = fromNztm([e, n]);
    assert.ok(Math.abs(e - east) < 0.002 && Math.abs(n - north) < 0.002, `${e} ${n}`);
    assert.ok(Math.abs(back[0] - at[0]) < 1e-8 && Math.abs(back[1] - at[1]) < 1e-8, String(back));
  }
});

test('the map covers New Zealand and nowhere else', () => {
  const covered = (at: LngLat) => inside(...toNztm(at));
  assert.ok(covered([174.7762, -41.2865]) && covered([168.2, -46.9]) && covered([178.5, -37.7]));
  // The Chathams, Sydney, Palo Alto, London, and Spain, which is straight through the Earth.
  for (const at of [[-176.5, -44], [151.2, -33.9], [-122.1, 37.4], [0, 51.5], [-5, 41.3], [-7, 40]] as LngLat[])
    assert.equal(covered(at), false, String(at));
});

test('Topo50 sheets and references', () => {
  const [e, n] = toNztm([174.7762, -41.2865]);
  assert.equal(gridReference(e, n), 'BQ31 487 279');
  assert.equal(sheet(1084000, 6234000), 'AS04');
  assert.equal(sheet(2091999, 4722001), 'CK45');
  assert.equal(sheet(1083999, 6234000), '');
  assert.equal(gridReference(1600000, 5400000), 'BR25 000 000');
});
