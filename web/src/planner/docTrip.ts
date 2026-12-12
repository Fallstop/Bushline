import { distance, type LngLat } from '../lib/geo.ts';
import { measure, same, type Leg, type Run, type Track, type Waypoint } from './model.ts';

/** Keep the source vertices and explicit breaks. Two distinct controls on a loop allow an
 * extension at the end without turning the original circuit into a zero-length leg. */
export function docTrip(id: string, name: string, lines: LngLat[][], closed = false, unformed = false): Track | undefined {
  const runs: Run[] = [];
  for (const line of lines) {
    const metres = measure(line);
    if (line.length < 2 || !metres) continue;
    runs.push({ kind: unformed ? 'route' : 'track', line, metres, name, closed, breakBefore: !!runs.length });
  }
  if (!runs.length) return;
  const start = runs[0].line[0], end = runs.at(-1)!.line.at(-1)!;
  const points: Waypoint[] = [{ at: start }];
  let legs: Leg[] = [{ runs }];
  if (same(start, end)) {
    let metres = 0, index = 1;
    const first = runs[0], line = first.line;
    while (index < line.length-1 && metres + distance(line[index-1],line[index]) < first.metres/2) {
      metres += distance(line[index-1],line[index]);
      index++;
    }
    const a = line.slice(0,index+1), b = line.slice(index);
    const rest = runs.slice(1);
    if (b.length > 1) rest.unshift({ ...first, line: b, metres: measure(b) });
    if (rest.length) {
      points.push({ at: line[index] });
      legs = [{ runs: [{ ...first, line: a, metres: measure(a) }] }, { runs: rest }];
    }
  }
  points.push({ at: end });
  return { type: 'route', id, name, updated: Date.now(), follow: true, legs, points };
}

export function backwards(leg: Leg): Leg {
  return { ...leg, runs: leg.runs.map((run, i) => ({
    ...run,
    line: run.line.slice().reverse(),
    ele: run.ele?.slice().reverse(),
    time: run.time?.slice().reverse(),
    breakBefore: leg.runs[i+1]?.breakBefore ?? false,
  })).reverse() };
}

/** The same two coordinates can delimit several different trails on a circuit. Index the
 * endpoints in the saved order so reversing a loop reverses both halves correctly. */
export function retained(original: Track | undefined, a: Waypoint, b: Waypoint) {
  const i = a.anchor, j = b.anchor;
  if (!original || i == null || j == null || !Number.isInteger(i) || !Number.isInteger(j) || Math.abs(i-j) !== 1 ||
      !original.points[i] || !original.points[j] || !same(a.at, original.points[i].at) || !same(b.at,original.points[j].at)) return;
  if (!(original.points[Math.max(i, j)].followIn ?? original.follow)) return;
  const leg = original.legs[Math.min(i,j)];
  if (!leg || leg.error) return;
  return i < j ? leg : backwards(leg);
}
