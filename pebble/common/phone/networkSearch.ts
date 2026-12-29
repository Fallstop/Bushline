import type { EN } from './geo.ts';
import { endId, junctionOf, startId, tileOf, type Attributes, type NetworkFile, type Tile } from './networkFile.ts';

// A* over the walking network, after toporender/blood/net/{class,snap,search,around}.blood.
// The two must agree: a route on the watch is the route the website and the app draw.

/** `Run.kind`. */
export const KIND = {
  track: 0, route: 1, cycle: 2, vehicle: 3, unmetalled: 4, metalled: 5, sealed: 6, highway: 7,
  /** A straight line: to the network, from it, across a gap in it, or in place of it. */
  offNetwork: 10,
} as const;
/** The bit of `Run.flags` for a closed line. */
export const CLOSED = 4;

/** What a metre costs on each kind of line. Motorways and ferries, 8 and 9, are never walked. */
const COST = [1, 1.15, 1, 1.1, 1.15, 1.2, 1.3, 2.5, Infinity, Infinity, 5];
const CLOSED_COST = 3;
/** A straight line, at this cost, is always in the running. */
const STRAIGHT_COST = 8;
const NEAR_M = 250;
const FAR_M = 2000;
const MOST_ENTRIES = 8;
const MOST_JUNCTIONS = 150000;
/** Junctions after which the goal's piece of the network counts as a large one. */
const MOST_AROUND = 2000;

export interface Run { kind: number; flags: number; name: string; metres: number; points: EN[] }
export interface Walk { followed: boolean; metres: number; runs: Run[] }

/** Where a journey can join the network: a place on an edge, `along` metres from its start. */
interface Entry { tile: Tile; edge: number; x: number; y: number; along: number; away: number; id: string; reversed: boolean }
/** How a junction was reached: along an edge from another, or from the entry the journey began with. */
type Step = { tile: Tile; edge: number; backwards: boolean; from: State } | { entry: Entry; toEnd: boolean };
interface State { id: number; cost: number; step: Step; done: boolean }
type Finish = { from: State; to: Entry; fromEnd: boolean } | { entry: Entry; to: Entry };

const costOf = ({ kind, flags }: Attributes) => COST[kind] * (flags & CLOSED ? CLOSED_COST : 1);
const rate = (tile: Tile, edge: number) => costOf(tile.kinds[tile.attributes[edge]]);

/** The walk between two NZTM points. Yields the tiles it cannot go on without, until `tiles` holds them. */
export function* search(file: NetworkFile, tiles: Map<number, Tile>, from: EN, to: EN): Generator<number[], Walk, void> {
  const q = file.quantum;
  // Nothing but ferries crosses Cook Strait.
  if (inNorthIsland(from) !== inNorthIsland(to)) return assemble(q, from, to, null);
  const a: EN = [from[0] / q, from[1] / q], b: EN = [to[0] / q, to[1] / q];

  function* need(wanted: number[]): Generator<number[], void, void> {
    for (;;) {
      const missing = wanted.filter((tile, i) => !tiles.has(tile) && wanted.indexOf(tile) === i);
      if (!missing.length) return;
      yield missing;
    }
  }
  function* within(point: EN, metres: number): Generator<number[], Entry[], void> {
    yield* need(file.around(point, metres / q));
    return entries(file, tiles, point, metres);
  }
  function* entriesNear(point: EN, wide: boolean): Generator<number[], Entry[], void> {
    if (wide) return yield* within(point, FAR_M);
    const near = yield* within(point, NEAR_M);
    return near.length ? near : (yield* within(point, FAR_M)).slice(0, 1);
  }

  let settled = 0, finish: Finish | null = null;
  for (const wide of [false, true]) {
    const reach = (wide ? FAR_M : NEAR_M) / q;
    // Both ends in one request, though each asks again for its own.
    yield* need(file.around(a, reach).concat(file.around(b, reach)));
    const starts = yield* entriesNear(a, wide), ends = yield* entriesNear(b, wide);

    let best = STRAIGHT_COST * apart(a[0], a[1], b[0], b[1]) * q;
    const open = new Heap<State>(), states = new Map<number, State>();
    const goals = new Map<number, { to: Entry; fromEnd: boolean }[]>();
    const goal = (id: number, to: Entry, fromEnd: boolean) => {
      const there = goals.get(id);
      if (there) there.push({ to, fromEnd }); else goals.set(id, [{ to, fromEnd }]);
    };
    const reached = (id: number, x: number, y: number, cost: number, step: Step) => {
      const known = states.get(id);
      if (known && known.cost <= cost) return;
      const state = { id, cost, step, done: false };
      states.set(id, state);
      open.push(cost + apart(x, y, b[0], b[1]) * q, state);
    };

    for (const to of ends) {
      goal(startId(to.tile, to.edge), to, false);
      goal(endId(to.tile, to.edge), to, true);
    }
    const around = new Around(goals.keys());
    if (ends.length) for (const entry of starts) {
      const { tile, edge } = entry, each = rate(tile, edge), length = tile.metres[edge];
      const along = forward(entry);
      for (const to of ends) if (to.id === entry.id) {
        const cost = COST[KIND.offNetwork] * (entry.away + to.away) + Math.abs(along - forward(to)) * each;
        if (cost < best) { best = cost; finish = { entry, to }; }
      }
      const first = tile.start[edge], last = tile.start[edge + 1] - 1, away = COST[KIND.offNetwork] * entry.away;
      reached(startId(tile, edge), tile.x[first], tile.y[first], away + entry.along * each, { entry, toEnd: false });
      reached(endId(tile, edge), tile.x[last], tile.y[last], away + (length - entry.along) * each, { entry, toEnd: true });
    }

    while (open.size && open.least < best && settled < MOST_JUNCTIONS) {
      const state = open.top, index = tileOf(state.id);
      if (!tiles.has(index) && around.cutOff(tiles, states)) break;
      yield* need([index]);
      const tile = tiles.get(index)!, junction = junctionOf(state.id);
      open.pop();
      if (state.done || states.get(state.id) !== state) continue;
      state.done = true;
      settled++;
      for (const { to, fromEnd } of goals.get(state.id) || []) {
        const onward = fromEnd ? to.tile.metres[to.edge] - to.along : to.along;
        const cost = state.cost + onward * rate(to.tile, to.edge) + COST[KIND.offNetwork] * to.away;
        if (cost < best) { best = cost; finish = { from: state, to, fromEnd }; }
      }
      for (let i = tile.endsAt[junction]; i < tile.endsAt[junction + 1]; i++) {
        const edge = tile.ends[i] >> 1, backwards = !!(tile.ends[i] & 1), each = rate(tile, edge);
        if (each === Infinity) continue;
        const point = backwards ? tile.start[edge] : tile.start[edge + 1] - 1;
        reached(backwards ? startId(tile, edge) : endId(tile, edge), tile.x[point], tile.y[point],
          state.cost + tile.metres[edge] * each, { tile, edge, backwards, from: state });
      }
    }
    if (finish || settled >= MOST_JUNCTIONS) break;
  }
  return assemble(q, from, to, finish);
}

/**
 * The network followed outwards from the goal over the tiles held, to learn whether the goal is on a piece that joins
 * nothing. Without that, a search looks at everything within reach of the start before it knows.
 */
class Around {
  /** Junctions still to be looked at. Those left lie in tiles that are not held. */
  private todo: number[];
  private readonly seen: Set<number>;
  /** The start is on the same piece, or the piece is a large one. */
  private done = false;

  constructor(goals: Iterable<number>) {
    this.seen = new Set(goals);
    this.todo = Array.from(this.seen);
  }

  /** Whether no way leads to the goal, as far as the tiles held can tell. */
  cutOff(tiles: Map<number, Tile>, reached: Map<number, State>): boolean {
    if (this.done) return false;
    const { seen, todo } = this, outside: number[] = [];
    while (todo.length) {
      const id = todo.pop()!, tile = tiles.get(tileOf(id)), junction = junctionOf(id);
      if (reached.has(id) || seen.size > MOST_AROUND) {
        this.done = true;
        return false;
      }
      if (!tile) {
        outside.push(id);
        continue;
      }
      for (let i = tile.endsAt[junction]; i < tile.endsAt[junction + 1]; i++) {
        const edge = tile.ends[i] >> 1;
        if (rate(tile, edge) === Infinity) continue;
        const next = tile.ends[i] & 1 ? startId(tile, edge) : endId(tile, edge);
        if (!seen.has(next)) {
          seen.add(next);
          todo.push(next);
        }
      }
    }
    this.todo = outside;
    return !outside.length;
  }
}

/** By the side of a line through Cook Strait, from the north-west to the narrows and on to the south-east. */
const inNorthIsland = ([east, north]: EN): boolean => {
  const south = 5435600 - north;
  return east > 1727300 + south * (south > 0 ? 0.55 : 0.45);
};

/** Metres along the edge from the end with the lower id, so both tiles' copies of an edge agree. */
const forward = ({ tile, edge, along, reversed }: Entry) => reversed ? tile.metres[edge] - along : along;

/** The nearest edges within `metres` of a point, nearest first. The tiles round it are there. */
function entries(file: NetworkFile, tiles: Map<number, Tile>, [x, y]: EN, metres: number): Entry[] {
  const q = file.quantum, r = metres / q, found: Entry[] = [];
  const x0 = Math.floor(x - r), y0 = Math.floor(y - r), x1 = Math.ceil(x + r), y1 = Math.ceil(y + r);
  for (const index of file.around([x, y], r)) {
    const tile = tiles.get(index)!, { box } = tile;
    for (let edge = 0; edge < tile.from.length; edge++) {
      const at = 4 * edge;
      if (box[at] > x1 || box[at + 2] < x0 || box[at + 1] > y1 || box[at + 3] < y0) continue;
      if (rate(tile, edge) === Infinity) continue;
      let best = Infinity, along = 0, nearX = 0, nearY = 0, run = 0;
      for (let i = tile.start[edge]; i < tile.start[edge + 1] - 1; i++) {
        const px = tile.x[i], py = tile.y[i], dx = tile.x[i + 1] - px, dy = tile.y[i + 1] - py;
        const square = dx * dx + dy * dy, length = Math.sqrt(square);
        const f = square ? clamp(((x - px) * dx + (y - py) * dy) / square) : 0;
        const cx = px + dx * f, cy = py + dy * f, away = (cx - x) * (cx - x) + (cy - y) * (cy - y);
        if (away < best) { best = away; along = run + length * f; nearX = cx; nearY = cy; }
        run += length;
      }
      if (best > r * r) continue;
      const one = startId(tile, edge), two = endId(tile, edge), reversed = one > two;
      let shape = 0;
      for (let i = tile.start[edge]; i < tile.start[edge + 1]; i++) shape += tile.x[i] * 31 + tile.y[i];
      const id = `${Math.min(one, two)}:${Math.max(one, two)}:${shape}`;
      found.push({ tile, edge, x: nearX * q, y: nearY * q, along: along * q, away: Math.sqrt(best) * q, id, reversed });
    }
  }
  const seen = new Set<string>();
  return found.sort((a, b) => a.away - b.away)
    .filter(({ id }) => !seen.has(id) && seen.add(id))
    .slice(0, MOST_ENTRIES);
}

const apart = (ax: number, ay: number, bx: number, by: number) => Math.sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by));
const clamp = (f: number) => Math.max(0, Math.min(1, f));

function assemble(q: number, from: EN, to: EN, finish: Finish | null): Walk {
  const runs: Run[] = [];
  let total = 0;
  const add = (kind: number, flags: number, name: string, points: EN[]) => {
    let metres = 0;
    for (let i = 1; i < points.length; i++) metres += apart(points[i - 1][0], points[i - 1][1], points[i][0], points[i][1]);
    if (!metres) return;
    total += metres;
    const last = runs[runs.length - 1];
    if (last && last.kind === kind && last.flags === flags && last.name === name) {
      for (let i = 1; i < points.length; i++) last.points.push(points[i]);
      last.metres += metres;
    } else runs.push({ kind, flags, name, metres, points });
  };
  const link = (a: EN, b: EN) => {
    if (apart(a[0], a[1], b[0], b[1]) >= 0.5) add(KIND.offNetwork, 0, '', [a, b]);
  };
  const edge = (tile: Tile, e: number, start: number, end: number) => {
    const { kind, flags, name } = tile.kinds[tile.attributes[e]];
    add(kind, flags, name, stretch(tile, e, start, end, q));
  };

  if (!finish) {
    link(from, to);
    return { followed: false, metres: total, runs };
  }
  const { to: goal } = finish;
  if ('entry' in finish) {
    const { entry } = finish, length = entry.tile.metres[entry.edge];
    link(from, [entry.x, entry.y]);
    edge(entry.tile, entry.edge, entry.along, entry.tile === goal.tile ? goal.along : length - goal.along);
  } else {
    const steps: { tile: Tile; edge: number; backwards: boolean }[] = [];
    let step = finish.from.step;
    for (; !('entry' in step); step = step.from.step) steps.push(step);
    const { entry, toEnd } = step;
    link(from, [entry.x, entry.y]);
    edge(entry.tile, entry.edge, entry.along, toEnd ? entry.tile.metres[entry.edge] : 0);
    for (const { tile, edge: e, backwards } of steps.reverse()) {
      // A metre past the end, so that rounding cannot leave the last point out.
      const whole = tile.metres[e] + 1;
      edge(tile, e, backwards ? whole : 0, backwards ? 0 : whole);
    }
    edge(goal.tile, goal.edge, finish.fromEnd ? goal.tile.metres[goal.edge] : 0, goal.along);
  }
  link([goal.x, goal.y], to);
  return { followed: true, metres: total, runs };
}

/** An edge's line between two distances along it, in metres, in the direction asked for. */
function stretch(tile: Tile, edge: number, from: number, to: number, q: number): EN[] {
  const low = Math.min(from, to) / q, high = Math.max(from, to) / q, points: EN[] = [];
  let run = 0;
  for (let i = tile.start[edge]; i < tile.start[edge + 1] - 1; i++) {
    const x = tile.x[i], y = tile.y[i], dx = tile.x[i + 1] - x, dy = tile.y[i + 1] - y;
    const length = Math.sqrt(dx * dx + dy * dy), start = run;
    run += length;
    if (run < low || start > high || !length) continue;
    const at = (f: number): EN => [(x + dx * f) * q, (y + dy * f) * q];
    if (!points.length) points.push(at(clamp((low - start) / length)));
    const next = at(clamp((Math.min(high, run) - start) / length)), last = points[points.length - 1];
    if (next[0] !== last[0] || next[1] !== last[1]) points.push(next);
  }
  return from > to ? points.reverse() : points;
}

class Heap<T> {
  private readonly keys: number[] = [];
  private readonly values: T[] = [];

  get size(): number { return this.keys.length; }
  get least(): number { return this.keys[0]; }
  get top(): T { return this.values[0]; }

  push(key: number, value: T): void {
    const { keys, values } = this;
    let i = keys.length;
    while (i) {
      const parent = i - 1 >> 1;
      if (keys[parent] <= key) break;
      keys[i] = keys[parent];
      values[i] = values[parent];
      i = parent;
    }
    keys[i] = key;
    values[i] = value;
  }

  pop(): void {
    const { keys, values } = this, key = keys.pop()!, value = values.pop()!, size = keys.length;
    if (!size) return;
    let i = 0;
    for (let child = 1; child < size; child = 2 * i + 1) {
      if (child + 1 < size && keys[child + 1] < keys[child]) child++;
      if (keys[child] >= key) break;
      keys[i] = keys[child];
      values[i] = values[child];
      i = child;
    }
    keys[i] = key;
    values[i] = value;
  }
}
