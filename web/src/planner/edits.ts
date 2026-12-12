import { same, valid, type Waypoint } from './model.ts';

export type Selection = { index: number; mode: 'select' | 'move' | 'insert' };
export type Edit = { op: 'put'; point: Waypoint } | { op: 'undo' | 'redo' | 'reverse' | 'loop' }
  | { op: 'remove'; index: number } | { op: 'name'; index: number; name: string }
  | { op: 'approach'; index: number; follow?: boolean };
export type History = { points: Waypoint[]; past: Waypoint[][]; future: Waypoint[][] };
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
  if (e.op === 'undo') return past.length ? { points: past.at(-1)!, past: past.slice(0,-1), future: [...future, old] } : h;
  if (e.op === 'redo') return future.length ? { points: future.at(-1)!, past: [...past, old], future: future.slice(0,-1) } : h;
  const points = old.slice();
  switch (e.op) {
    case 'put': {
      if (!valid(e.point.at)) return h;
      const move = selected?.mode === 'move';
      const index = !selected || selected.mode === 'select' ? points.length : selected.index + (move ? 0 : 1);
      if (move && !points[index]) return h;
      const prev = points[index-1], next = points[index + Number(move)];
      if ((prev && same(prev.at, e.point.at)) || (next && same(next.at, e.point.at))) return h;
      // On insertion, both new halves inherit the old approach. On move keep this leg's mode.
      points.splice(index, Number(move), approach(e.point, points[index]?.followIn));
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
  return { points, past: [...past.slice(1-cap), old], future: [] };
}
