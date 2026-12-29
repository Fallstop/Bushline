import { same, valid, type Waypoint } from './model.ts';

export type Selection = { index: number; mode: 'select' | 'move' | 'insert' };
export type Edit = { op: 'put'; point: Waypoint } | { op: 'undo' | 'redo' | 'reverse' | 'loop' }
  | { op: 'remove'; index: number } | { op: 'name'; index: number; name: string }
  | { op: 'approach'; index: number; follow?: boolean } | { op: 'end'; arriving: boolean };
/** A point on its own is where the route starts, or with `arriving` where it ends. */
export type Step = { points: Waypoint[]; arriving?: boolean };
export type History = Step & { past: Step[]; future: Step[] };
export const waypointLimit = 512;
const cap = 64;

function approach(p: Waypoint, follow: boolean | undefined) {
  if (p.followIn === follow) return p;
  const next = { ...p };
  if (follow == null) delete next.followIn;
  else next.followIn = follow;
  return next;
}

export function applyEdit(h: History, e: Edit, selected?: Selection): History {
  const { points: old, past, future } = h;
  const now: Step = { points: old, arriving: h.arriving };
  // Changing the end is no step, so a point that stays on its own keeps the end chosen since.
  const step = (to: Step): Step => old.length === 1 && to.points.length === 1 ? { ...to, arriving: h.arriving } : to;
  if (e.op === 'undo') return past.length ? { ...step(past.at(-1)!), past: past.slice(0,-1), future: [...future, now] } : h;
  if (e.op === 'redo') return future.length ? { ...step(future.at(-1)!), past: [...past, now], future: future.slice(0,-1) } : h;
  // What Undo took back belonged to the other end, so Redo stops here as after any edit.
  if (e.op === 'end') return old.length === 1 && e.arriving !== !!h.arriving ? { ...now, arriving: e.arriving, past, future: [] } : h;
  const points = old.slice();
  let { arriving } = h;
  switch (e.op) {
    case 'put': {
      if (!valid(e.point.at)) return h;
      const move = selected?.mode === 'move';
      const index = selected && selected.mode !== 'select' ? selected.index + (move ? 0 : 1) : arriving ? 0 : points.length;
      if (move && !points[index]) return h;
      const prev = points[index-1], next = points[index + Number(move)];
      if ((prev && same(prev.at, e.point.at)) || (next && same(next.at, e.point.at))) return h;
      // On insertion, both new halves inherit the old approach. On move keep this leg's mode.
      points.splice(index, Number(move), approach(e.point, points[index]?.followIn));
      if (!move) arriving = false;
      break;
    }
    case 'approach':
      if (e.index < 1 || !points[e.index] || points[e.index].followIn === e.follow) return h;
      points[e.index] = approach(points[e.index], e.follow);
      break;
    case 'name': {
      if (!points[e.index]) return h;
      const name = e.name.trim().slice(0, 160);
      if (name === (points[e.index].name ?? '')) return h;
      points[e.index] = { ...points[e.index], name: name || undefined };
      break;
    }
    case 'remove':
      if (!points[e.index]) return h;
      points.splice(e.index, 1);
      if (e.index === 0 && points.length) points[0] = approach(points[0], undefined);
      // Of two points one is left, which stays the end that it was.
      arriving = points.length === 1 && e.index === 0;
      break;
    case 'reverse':
      if (old.length < 2) return h;
      for (let i = 0; i < points.length; i++) {
        const j = points.length - 1 - i;
        points[i] = approach(old[j], old[j + 1]?.followIn);
      }
      break;
    case 'loop':
      if (old.length < 2 || same(old[0].at, old.at(-1)!.at)) return h;
      points.push(old[0]);
  }
  if (points.length > waypointLimit) return h;
  return { points, arriving, past: [...past.slice(1-cap), now], future: [] };
}
