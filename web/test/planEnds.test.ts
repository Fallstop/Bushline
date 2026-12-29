import assert from 'node:assert/strict';
import { test } from 'node:test';
import { applyEdit, type Edit, type History } from '../src/planner/edits.ts';
import type { Waypoint } from '../src/planner/model.ts';

const hut: Waypoint = { at: [170.09, -43.71], name: 'Mueller Hut', site: true };
const village: Waypoint = { at: [170.1, -43.73], name: 'Village' };
const lake: Waypoint = { at: [170.17, -43.69] };
const begun: History = { points: [hut], past: [], future: [] };
const run = (h: History, ...edits: Edit[]) => edits.reduce((state, e) => applyEdit(state, e), h);
const names = (h: History) => h.points.map((p) => p.name ?? '?').join(' > ');
const to: Edit = { op: 'end', arriving: true }, from: Edit = { op: 'end', arriving: false };
const put = (point: Waypoint): Edit => ({ op: 'put', point });
const undo: Edit = { op: 'undo' }, redo: Edit = { op: 'redo' };

test('the second point goes before a place the route leads to, and later ones after both', () => {
  assert.equal(names(run(begun, put(village), put(lake))), 'Mueller Hut > Village > ?');
  const there = run(begun, to, put(village), put(lake));
  assert.equal(names(there), 'Village > Mueller Hut > ?');
  assert.ok(!there.arriving);
  assert.equal(names(run(begun, to, from, put(village))), 'Mueller Hut > Village');
});

test('Undo and Redo keep the end, and a switch ends what Redo had', () => {
  const routed = run(begun, to, put(village));
  const back = run(routed, undo);
  assert.equal(names(back), 'Mueller Hut');
  assert.equal(back.arriving, true);
  assert.equal(names(run(back, redo)), 'Village > Mueller Hut');
  assert.ok(!run(back, redo).arriving);
  assert.equal(names(run(back, redo, undo, put(lake))), '? > Mueller Hut');
  const switched = run(back, from);
  assert.equal(switched.future.length, 0);
  assert.equal(names(run(switched, put(village))), 'Mueller Hut > Village');
  assert.equal(run(back, to), back);
  // The switch is no step of its own, and undoing an older one leaves it alone.
  assert.equal(run(begun, to).past.length, 0);
  const named = run(begun, { op: 'name', index: 0, name: 'Hut' }, to, undo);
  assert.equal(names(named), 'Mueller Hut');
  assert.equal(named.arriving, true);
  assert.equal(run(named, from, redo).arriving, false);
});

test('of two points the one left stays the end that it was', () => {
  const routed = run(begun, put(village));
  const arrival = run(routed, { op: 'remove', index: 0 });
  assert.equal(names(arrival), 'Village');
  assert.equal(arrival.arriving, true);
  assert.equal(names(run(arrival, put(lake))), '? > Village');
  assert.ok(!run(routed, { op: 'remove', index: 1 }).arriving);
  const three = run(routed, put(lake), { op: 'remove', index: 0 });
  assert.ok(!three.arriving);
});

test('a plan begun again starts at its first point', () => {
  const empty = run(begun, to, { op: 'remove', index: 0 });
  assert.equal(empty.points.length, 0);
  assert.equal(names(run(empty, put(village), put(lake))), 'Village > ?');
  assert.equal(run(empty, undo).arriving, true);
  assert.equal(run(empty, to), empty);
});

test('naming or moving a lone point keeps its end, and the same place cannot be both', () => {
  const there = run(begun, to);
  assert.equal(run(there, { op: 'name', index: 0, name: 'Hut' }).arriving, true);
  const moved = applyEdit(there, put(lake), { mode: 'move', index: 0 });
  assert.equal(moved.arriving, true);
  assert.equal(names(run(moved, put(village))), 'Village > ?');
  assert.equal(run(there, put(hut)), there);
  const both = run(there, put(village));
  assert.equal(run(both, to), both);
});
