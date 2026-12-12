import { distance, type LngLat } from '../lib/geo.ts';
import { valid, type Run, type Track } from '../planner/model.ts';

export interface Fix { at: LngLat; time: number; accuracy: number }
export interface Head {
  id: string;
  revision: number;
  started: number;
  updated: number;
  activeMs: number;
  metres: number;
  fixes: number;
  segments: number;
  last?: Fix;
}
export const emptyWalk = (id: string, started: number): Head =>
  ({ id, revision: 1, started, updated: started, activeMs: 0, metres: 0, fixes: 0, segments: 0 });

// Keep only the tail page mutable. Its largest transaction is 3 KiB plus the header.
// Epoch milliseconds are exact doubles. The sign marks a segment start, including after a pause.
export const PAGE_SIZE = 128;
const WIDTH = 3;
export const pageIndex = (count: number) => Math.floor((count - 1) / PAGE_SIZE);
export interface Sample { fix: Fix; split: boolean; metres: number }
export const MAX_GAP = 30000;
export const MAX_ERROR = 50;

export function usable(fix: Fix, now: number, since: number) {
  return valid(fix.at) && Number.isFinite(fix.accuracy) && fix.accuracy > 0 && fix.accuracy <= MAX_ERROR &&
    fix.time > 0 && fix.time >= Math.max(since, now - MAX_GAP) && fix.time <= now + 1000;
}

/** `seen` includes good stationary fixes, so resting at a hut doesn't break the walk.
 * A jump or lost signal starts a new segment and never adds distance across the gap. */
export function sample(head: Head, fix: Fix, seen?: number): Sample | undefined {
  const last = head.last;
  if (last && (fix.time <= last.time || (seen != null && fix.time <= seen))) return;
  const split = !last || seen == null || fix.time - seen > MAX_GAP;
  if (split) return { fix, split, metres: 0 };
  const metres = distance(last.at, fix.at);
  if (metres < Math.max(4, Math.min(last.accuracy, fix.accuracy) * 0.6)) return;
  if (metres > 15 * (fix.time - last.time) / 1000 + fix.accuracy + last.accuracy)
    return { fix, split: true, metres: 0 };
  return { fix, split, metres };
}

export function append(head: Head, tail: Float64Array, next: Sample, elapsed: number) {
  const { fix, split, metres } = next;
  const offset = head.fixes % PAGE_SIZE * WIDTH;
  const page = new Float64Array(offset + WIDTH);
  if (offset) page.set(tail);
  page.set([fix.at[0], fix.at[1], split ? -fix.time : fix.time], offset);
  return { page, head: {
    ...head, revision: head.revision + 1, updated: fix.time, activeMs: elapsed, last: fix,
    metres: head.metres + metres, fixes: head.fixes + 1, segments: head.segments + Number(split),
  } };
}

export function readPages(head: Head, pages: Float64Array[]) {
  const runs: Run[] = [];
  let count = 0, lastTime = 0;
  for (const page of pages) {
    if (!(page instanceof Float64Array) || page.length !== Math.min(PAGE_SIZE, head.fixes - count) * WIDTH)
      throw new Error('Incomplete recording');
    for (let i = 0; i < page.length; i += WIDTH) {
      const at: LngLat = [page[i], page[i+1]], stamp = page[i+2], time = Math.abs(stamp);
      if (stamp < 0) runs.push({ kind: 'recorded', line: [], time: [], metres: 0, breakBefore: runs.length > 0 });
      const run = runs.at(-1);
      if (!run || !valid(at) || !(time > lastTime)) throw new Error('Invalid recorded position');
      const prev = run.line.at(-1);
      if (prev) run.metres += distance(prev, at);
      run.line.push(at);
      run.time!.push(new Date(time).toISOString());
      lastTime = time;
      count++;
    }
  }
  if (count !== head.fixes || runs.length !== head.segments) throw new Error('Missing walk positions');
  return runs;
}

export function asTrack(head: Head, pages: Float64Array[], name: string, updated: number): Track {
  const runs = readPages(head, pages);
  if (!runs.some((r) => r.line.length > 1)) throw new Error('No continuous line');
  const { started, updated: ended, activeMs, fixes, segments } = head;
  return {
    id: head.id, type: 'route', name, updated, walk: { started, ended, activeMs, fixes, segments },
    points: [{ at: runs[0].line[0] }, { at: runs.at(-1)!.line.at(-1)! }],
    legs: [{ runs }], follow: false,
  };
}

export function duration(ms: number) {
  const seconds = Math.floor(Math.max(0, ms) / 1000);
  return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
    .map((n) => String(n).padStart(2, '0')).join(':');
}
