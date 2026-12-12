import { distance, type LngLat } from '../lib/geo.ts';
import { same, type Bounds, type Leg, type Run, type Waypoint } from './model.ts';

export type Fix = { at: LngLat; accuracy: number; time: number };
export interface Stretch { end: number; kind: Run['kind']; closed?: boolean; name?: string }
interface Block { start: number; end: number; bounds: Bounds }
export interface Control { at: LngLat; name: string; metres: number }
export interface Course {
  controls: Control[];
  points: LngLat[];
  metres: Float64Array;
  length: number;
  stretches: Stretch[];
  bounds: Bounds;
  blocks: Block[];
}

function extend(b: Bounds, [x,y]: LngLat) {
  b[0] = Math.min(b[0],x); b[1] = Math.min(b[1],y);
  b[2] = Math.max(b[2],x); b[3] = Math.max(b[3],y);
}

function indexCourse(points: LngLat[], stretches: Stretch[], offsets?: Float64Array): Course {
  const bounds: Bounds = [180,90,-180,-90], blocks: Block[] = [];
  const metres = offsets ?? new Float64Array(points.length);
  extend(bounds,points[0]);
  for (let i=1; i<points.length; i++) {
    if ((i-1)%64 === 0) {
      const [x,y] = points[i-1];
      blocks.push({start:i, end:Math.min(i+63,points.length-1), bounds:[x,y,x,y]});
    }
    extend(blocks.at(-1)!.bounds,points[i]);
    extend(bounds,points[i]);
    if (!offsets) metres[i] = metres[i-1]+distance(points[i-1],points[i]);
  }
  return { controls: [], points, metres, length:metres.at(-1)!, stretches, bounds, blocks };
}

/** Keep references to existing vertices and a distance column. A missing segment
 * ends a section, even when two samples either side of the gap coincide. */
export function courses(legs: Leg[], waypoints: Waypoint[] = []) {
  const sections: Course[] = [];
  const aligned = waypoints.length === legs.length + 1;
  let points: LngLat[] = [], stretches: Stretch[] = [];
  const controls: { index: number; name: string }[] = [];
  function mark(index: number, waypoint: Waypoint) {
    const name = waypoint.name?.trim();
    if (name && controls.at(-1)?.index !== index && points[index] && same(waypoint.at, points[index]))
      controls.push({ index, name });
  }
  function finish() {
    if (points.length >= 2) {
      const course = indexCourse(points, stretches);
      for (const { index, name } of controls)
        course.controls.push({ name, at: points[index], metres: course.metres[index] });
      if (course.length > 0) sections.push(course);
    }
    points=[]; stretches=[]; controls.length=0;
  }
  for (const [i,leg] of legs.entries()) {
    for (const [j,run] of leg.runs.entries()) {
      if (run.breakBefore || (points.length && run.line.length && !same(points.at(-1)!,run.line[0]))) finish();
      const start = points.length;
      for (const point of run.line) if (!points.length || !same(points.at(-1)!,point)) points.push(point);
      if (aligned && !j) mark(Math.max(start-1,0), waypoints[i]);
      if (points.length > Math.max(1,start))
        stretches.push({ end:points.length-1, kind:run.kind, closed:run.closed, name:run.name });
    }
    if (aligned) mark(points.length-1, waypoints[i+1]);
  }
  finish();
  // A GPX can carry an ordered list of route points but only one leg for the whole file.
  // Use each actual visit once. The final control belongs to the end, even on a loop.
  if (!aligned && waypoints.some(p => p.name)) {
    let next = 0;
    for (const course of sections) {
      const last = course === sections.at(-1);
      for (let i = 0; i < course.points.length && next < waypoints.length; i++) {
        if (next === waypoints.length - 1 && (!last || i !== course.points.length-1)) continue;
        const at = course.points[i], control = waypoints[next];
        if (!same(control.at, at)) continue;
        next++;
        if (control.name?.trim()) course.controls.push({ at, name:control.name.trim(), metres:course.metres[i] });
      }
    }
  }
  return sections;
}

/** Return the next visit by distance, independent of the traveller's proximity to another branch. */
export function nextControl(course: Course, reverse: boolean, done: number) {
  const list = course.controls;
  const at = (p: Control) => reverse ? course.length - p.metres : p.metres;
  let low = 0, high = list.length;
  while (low < high) {
    const mid = (low + high) >>> 1;
    if ((at(list[mid]) > done) === reverse) low = mid + 1;
    else high = mid;
  }
  const point = list[reverse ? low - 1 : low];
  if (point) return { ...point, ahead: at(point) - done };
}

/** Index of the first vertex at or beyond a distance on a continuous piece. */
function lowerBound(metres: Float64Array, at: number) {
  let lo = 0, hi = metres.length - 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (metres[mid] < at) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

function pointAt(course: Course, i: number, distance: number): LngLat {
  const { points, metres } = course;
  if (i === 0 || metres[i] === distance) return points[i];
  const a = points[i-1], b = points[i];
  const t = (distance - metres[i-1]) / (metres[i] - metres[i-1]);
  return [wrap(a[0] + t * wrap(b[0]-a[0])), a[1] + t * (b[1] - a[1])];
}

/** A section keeps the original metres and point references. Only new endpoints
 * need interpolation. A marking applies to the segment arriving at its end. */
export function clipCourse(source: Course, from: number, to: number): Course {
  if (!(from >= 0 && from < to && to <= source.length)) throw RangeError('Choose a stretch of this section.');
  if (from === 0 && to === source.length) return source;
  const a = lowerBound(source.metres, from), b = lowerBound(source.metres, to);
  const first = source.metres[a] === from ? a + 1 : a;
  const points = [pointAt(source, a, from)];
  const metres = new Float64Array(b - first + 2);
  for (let i = first; i < b; i++) {
    metres[points.length] = source.metres[i] - from;
    points.push(source.points[i]);
  }
  metres[points.length] = to - from;
  points.push(pointAt(source, b, to));
  const stretches: Stretch[] = [];
  for (const s of source.stretches) {
    if (s.end < first) continue;
    stretches.push({ ...s, end: Math.min(s.end, b) - first + 1 });
    if (s.end >= b) break;
  }
  const clipped = indexCourse(points, stretches, metres);
  for (const p of source.controls) if (p.metres >= from && p.metres <= to)
    clipped.controls.push({ ...p, metres: p.metres - from });
  return clipped;
}

/** Build a display line once per choice. Join adjacent stretches with the same
 * appearance without discarding their separate names and classifications for matching. */
export function courseLine(course: Course, reverse: boolean): Leg[] {
  const { points, metres } = course;
  const runs: Run[] = [];
  let start = 0;
  for (const s of course.stretches) {
    const previous = runs.at(-1);
    const kind = s.kind === 'straight' || s.kind === 'recorded' ? s.kind : 'track';
    const length = metres[s.end] - metres[start];
    if (previous && previous.kind === kind && !!previous.closed === !!s.closed) {
      for (let i = start + 1; i <= s.end; i++) previous.line.push(points[i]);
      previous.metres += length;
    } else {
      runs.push({ kind, metres: length, closed: s.closed, line: points.slice(start, s.end + 1) });
    }
    start = s.end;
  }
  if (reverse) {
    runs.reverse();
    for (const run of runs) run.line.reverse();
  }
  return [{ runs }];
}

export interface Match {
  fix: Fix;
  along: number;
  away: number;
  segment: number;
  stretch: Stretch;
}
export type Progress =
  | { status:'matched'; match: Match }
  | { status:'off'; away: number }
  | { status:'ambiguous' | 'jump' | 'poor' | 'stale' };

function wrap(angle: number) { return angle > 180 ? angle-360 : angle < -180 ? angle+360 : angle; }

/** Mirror the Android walking policy. Project in a local tangent plane and only
 * compare local minima. A long series of very short segments is one path, not
 * many competing branches. Only a successful fix becomes the next anchor. */
export function progress(course: Course, fix: Fix, now: number, anchor?: Match): Progress {
  const { time, at:[x,y], accuracy } = fix;
  if (!Number.isFinite(time) || now-time > 30000 || time-now > 1000 || (anchor && time < anchor.fix.time))
    return { status:'stale' };
  if (![x,y,accuracy].every(Number.isFinite) || Math.abs(y)>90 || Math.abs(x)>180 || accuracy<0 || accuracy>50)
    return { status:'poor' };
  const { points, metres } = course;
  const sy = 111195.08, sx = sy * Math.cos(y*Math.PI/180);
  const limit = 30 + accuracy;
  const travel = anchor && time-anchor.fix.time < 120000
    ? 4 * (time-anchor.fix.time)/1000 + anchor.fix.accuracy + accuracy : Infinity;
  let nearest = Infinity;
  const candidates: { segment:number; along:number; away:number }[] = [];
  for (const block of course.blocks) {
    const [w,s,e,n] = block.bounds;
    const north = Math.max(0,s-y,y-n)*sy;
    const east = e-w>180 || (x>=w && x<=e) ? 0 : Math.min(Math.abs(wrap(x-w)),Math.abs(wrap(x-e)))*sx;
    if (east*east+north*north > Math.max(nearest,limit*limit)) continue;
    for (let i=block.start;i<=block.end;i++) {
      const a=points[i-1], b=points[i];
      const ax = wrap(a[0]-x)*sx, ay = (a[1]-y)*sy;
      const dx = wrap(b[0]-a[0])*sx, dy = (b[1]-a[1])*sy;
      const f = Math.max(0, Math.min(1, -(ax*dx+ay*dy)/(dx*dx+dy*dy || 1)));
      const vx = ax+f*dx, vy = ay+f*dy;
      const square = vx*vx+vy*vy;
      if (square < nearest) nearest = square;
      if (square > limit*limit) continue;
      // Each shared endpoint belongs to the preceding segment. If moving
      // forward would bring us closer it cannot be a local minimum.
      if (f === 0 && i>1) continue;
      if (f === 1 && i+1<points.length) {
        const c = points[i+1];
        if (vx*wrap(c[0]-b[0])*sx + vy*(c[1]-b[1])*sy < 0) continue;
      }
      const along=metres[i-1]+f*(metres[i]-metres[i-1]);
      if (anchor && Math.abs(along-anchor.along)>travel) continue;
      candidates.push({ segment:i, along, away:Math.sqrt(square) });
    }
  }
  if (nearest>limit*limit) return { status:'off', away:Math.sqrt(nearest) };
  if (!candidates.length) return { status:'jump' };
  let best = candidates[0];
  for (const c of candidates) if (c.away < best.away) best = c;
  if (candidates.some(c => c.away <= best.away+accuracy && Math.abs(c.along-best.along)>20))
    return { status:'ambiguous' };
  let lo = 0, hi = course.stretches.length - 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (course.stretches[mid].end < best.segment) lo = mid + 1;
    else hi = mid;
  }
  const stretch = course.stretches[lo];
  return { status:'matched', match:{ fix,...best,stretch } };
}

export function travelled(course: Course, match: Match, reverse: boolean) {
  const done = reverse ? course.length-match.along : match.along;
  return { done, left:reverse ? match.along : course.length-done, fraction:done/course.length };
}

/** Suggest a piece only when a recent, accurate fix is already on one.
 * Someone planning from home should always see the recorded start. */
export function suggestedCourse(sections: Course[], position: Fix | undefined, now: number) {
  let index = 0, reverse = false, nearest = Infinity;
  if (position) sections.forEach((line, i) => {
    const reading = progress(line, position, now);
    const away = reading.status === 'matched' ? reading.match.away : reading.status === 'ambiguous' ? 0 : Infinity;
    if (away >= nearest) return;
    nearest = away;
    index = i;
    const first = line.points[0], last = line.points.at(-1)!;
    reverse = distance(first, last) >= 50 && distance(position.at, last) < distance(position.at, first);
  });
  return { index, reverse };
}
