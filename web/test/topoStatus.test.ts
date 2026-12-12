import assert from 'node:assert/strict';
import { test } from 'node:test';
import { statusReporter, type TopoStatus } from '../src/map/topoStatus.ts';

test('a final idle frame reports coverage changes immediately even inside the HUD throttle', () => {
  const delivered: TopoStatus[] = [];
  const report = statusReporter(s => delivered.push(s));
  const tiles = { shown: 2, loading: 0, failed: 0, unavailable: 2, reduced: false };
  const busy = { tiles: 8, bytes: 1600, lastBytes: 50, inflight: 1 };
  report({ state: 'drawing', pack: 'Topo250', tiles, net: busy });
  report({ state: 'drawing', pack: 'Topo50', tiles, net: busy });
  // The hot path mutates this counter object in place on each frame.
  tiles.shown = 0;
  report({ state: 'drawing', pack: 'Topo50', tiles, net: busy });
  report({ state: 'drawing', pack: 'Topo50', tiles, net: { ...busy, inflight: 0 } });
  assert.deepEqual(delivered.map(s => [s.pack, s.tiles.shown, s.net?.inflight]), [
    ['Topo250', 2, 1], ['Topo50', 2, 1], ['Topo50', 0, 1], ['Topo50', 0, 0],
  ]);
});
