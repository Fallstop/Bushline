import { distance, type EN } from '../../common/phone/geo.ts';
import { FINISH, WAYPOINT, type Stop } from '../../common/phone/route.ts';
import { KIND } from '../../common/phone/messages.ts';
import places from './places.json' with { type: 'json' };

const REACH_M = 150;
const FINISH_M = 200;   // around the end a stay counts from further off: the track often stops short of it
const SAME_M = 150;     // along the line: a hut and its campsite are one stop
const SAME_PASS_M = 25;
const AT_END_M = 60;
const MOST = 24;
const RANK = [KIND.hut, KIND.campsite, KIND.shelter, WAYPOINT] as number[];

export interface Spot { kind: number; id: number; name: string; at: EN }

/** Every hut, campsite and shelter in the country. */
const stays = (places.stays as [number, number, number, number, number, string][])
  .map(([id, kind, e, n, , name]): Spot => ({ kind, id, name, at: [e, n] }));

/** The hut, campsite or shelter at a point. */
export function stayAt(at: EN): Spot | null {
  let best: Spot | null = null, least = 60;
  for (const stay of stays) {
    const away = distance(stay.at, at);
    if (away < least) { least = away; best = stay; }
  }
  return best;
}

export const stayOf = (id: number): Spot | undefined => stays.filter((stay) => stay.id === id)[0];

export function pointAlong(line: EN[], metres: number): EN {
  let i = 1;
  for (; i < line.length - 1 && metres > distance(line[i - 1], line[i]); i++) metres -= distance(line[i - 1], line[i]);
  const [a, b] = [line[i - 1], line[i]], part = Math.min(1, metres / (distance(a, b) || 1));
  return [a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part];
}

/** The first pass of a line by a point that is about as close as any: how far away, and metres along. */
function passes(line: EN[], [x, y]: EN): { away: number; along: number } | null {
  let along = 0, least = REACH_M;
  const near: { away: number; along: number }[] = [];
  for (let i = 1; i < line.length; i++) {
    const [ax, ay] = line[i - 1], [bx, by] = line[i], dx = bx - ax, dy = by - ay, length = Math.sqrt(dx * dx + dy * dy);
    if (Math.min(ax, bx) - x <= REACH_M && x - Math.max(ax, bx) <= REACH_M && Math.min(ay, by) - y <= REACH_M && y - Math.max(ay, by) <= REACH_M) {
      const part = length ? Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / (length * length))) : 0;
      const away = Math.hypot(ax + dx * part - x, ay + dy * part - y);
      if (away <= REACH_M) near.push({ away, along: along + length * part });
      least = Math.min(least, away);
    }
    along += length;
  }
  let first: { away: number; along: number } | null = null;
  for (const pass of near) {
    if (first && pass.along - first.along > 2 * REACH_M) break;
    if (first ? pass.away < first.away : pass.away <= least + SAME_PASS_M) first = pass;
  }
  return first;
}

/** What a line passes, in order, and where it ends: a stay there, or else `finish`. */
export function stopsAlong(line: EN[], metres: number, loop: boolean, waypoints: Spot[], finish = 'Finish'): Stop[] {
  const end = line[line.length - 1];
  const found: Stop[] = [];
  let last: { away: number; stop: Stop } | null = null;
  let west = Infinity, south = Infinity, east = -Infinity, north = -Infinity;
  for (const [e, n] of line) {
    west = Math.min(west, e);
    south = Math.min(south, n);
    east = Math.max(east, e);
    north = Math.max(north, n);
  }
  for (const spot of stays.concat(waypoints)) {
    const [e, n] = spot.at;
    if (e < west - FINISH_M || e > east + FINISH_M || n < south - FINISH_M || n > north + FINISH_M) continue;
    const away = distance(spot.at, end);
    const ends = !loop && spot.kind !== WAYPOINT && away <= FINISH_M && away < distance(spot.at, line[0]);
    const along = passes(line, spot.at)?.along ?? (ends ? metres : null);
    if (along === null) continue;
    const stop = { along, kind: spot.kind, id: spot.id, name: spot.name };
    if (ends) {
      // Passed on the way as well, it is still where the walk ends.
      if (metres - stop.along > FINISH_M) stop.along = metres;
      if (!last || rank(stop) < rank(last.stop) || (stop.kind === last.stop.kind && away < last.away)) last = { away, stop };
    }
    // A place marked at the very end is its name.
    if (spot.kind === WAYPOINT && metres - stop.along < AT_END_M) finish = spot.name;
    else found.push(stop);
  }
  const ending = last ? last.stop : { along: metres, kind: FINISH, id: 0, name: finish };
  const kept: Stop[] = [];
  for (const stop of found.sort((a, b) => rank(a) - rank(b) || a.along - b.along)) {
    if (stop === ending || stop.along >= ending.along - (last ? SAME_M : 0)) continue;
    if (!kept.some((k) => Math.abs(k.along - stop.along) < SAME_M && rank(k) < rank(stop))) kept.push(stop);
  }
  kept.sort((a, b) => a.along - b.along);
  while (kept.length > MOST - 1) kept.splice(leastWorth(kept, metres), 1);
  return kept.concat(ending);
}

const rank = (stop: Stop) => RANK.indexOf(stop.kind);

/** Of the least kind there is, the one with the others closest around it. */
function leastWorth(stops: Stop[], metres: number): number {
  const least = Math.max(...stops.map(rank));
  let at = 0, room = Infinity;
  stops.forEach((stop, i) => {
    const around = (stops[i + 1]?.along ?? metres) - (stops[i - 1]?.along ?? 0);
    if (rank(stop) === least && around < room) { room = around; at = i; }
  });
  return at;
}
