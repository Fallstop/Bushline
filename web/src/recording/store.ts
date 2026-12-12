import { create } from 'zustand';
import type { LngLat } from '../lib/geo';
import { observePosition } from '../lib/positions';
import { newId, RevisionChanged } from '../planner/library';
import { commit, discard, finish, readJournal } from './journal';
import { append, emptyWalk, MAX_ERROR, PAGE_SIZE, readPages, sample, usable, type Fix, type Head } from './trail';

interface Trace { history: LngLat[][]; tail: LngLat[] }
interface Walk {
  ready: boolean;
  busy: boolean;
  head?: Head;
  active?: { since: number; elapsed: number };
  trace?: Trace;
  accuracy?: number;
  warning?: string;
  error?: string;
}
const empty: Walk = { ready: true, busy: false };
export const useWalk = create<Walk>(() => ({ ...empty, ready: false }));
const get = useWalk.getState, update = useWalk.setState;
const reset = (state: Partial<Walk>) => update({ ...empty, ...state }, true);

let release: (() => void) | undefined;
let unlock: (() => void) | undefined;
let tail: Float64Array = new Float64Array();
let seen: number | undefined;
let writing: Promise<void> | undefined;
let queued: Fix | undefined;
let version = 0;

// Finished pieces change only at a page boundary or a gap. The map receives at most
// 128 points on a normal fix, even several hours into a walk.
function extend(trace: Trace, at: LngLat, split: boolean): Trace {
  if (!split && trace.tail.length < PAGE_SIZE) return { history: trace.history, tail: [...trace.tail, at] };
  const history = trace.tail.length > 1 ? [...trace.history, trace.tail] : trace.history;
  return { history, tail: split ? [at] : [trace.tail.at(-1)!, at] };
}

export async function loadWalk(withLine = false) {
  if (get().active || get().busy) return;
  const token = ++version;
  update({ busy: true });
  try {
    const { head, pages } = await readJournal(withLine);
    if (version !== token) return;
    let trace: Trace | undefined;
    if (head && withLine) {
      trace = { history: readPages(head, pages).map((r) => r.line).filter((line) => line.length > 1), tail: [] };
    }
    reset({ head, trace });
  } catch {
    if (version === token) update({ ready: false, busy: false, error: 'Can’t open the walk in this browser. Check site storage.' });
  }
}

// Where supported, also keep other tabs from starting, finishing or discarding an
// active walk. Revision checks in the journal remain authoritative.
async function claim() {
  if (!navigator.locks) return;
  await new Promise<void>((resolve, reject) => {
    navigator.locks.request('bushline-walk', { ifAvailable: true }, (lock) => {
      if (!lock) return reject(new RevisionChanged());
      return new Promise<void>((done) => { unlock = done; resolve(); });
    }).catch(reject);
  });
}

function stopFeed() {
  release?.();
  release = undefined;
  seen = undefined;
}
function releaseLock() {
  unlock?.();
  unlock = undefined;
}

function failed(e: unknown) {
  stopFeed();
  releaseLock();
  queued = undefined;
  if (e instanceof RevisionChanged) {
    reset({ ready: false, error: 'Another tab is using this walk. Pause it there, then reopen it here.' });
  } else {
    update({ active: undefined, busy: false, error: 'Couldn’t save this change. Check available space. Earlier positions are still saved.' });
  }
}

async function writeFix(fix: Fix) {
  const { head, active, trace } = get();
  if (!head || !active || !trace) return;
  const next = sample(head, fix, seen);
  seen = Math.max(fix.time, seen ?? 0);
  if (!next) return;
  const value = append(head, tail, next, active.elapsed + Math.max(0, fix.time - active.since));
  await commit(head, value.head, value.page);
  tail = value.page;
  update({ head: value.head, trace: extend(trace, fix.at, next.split) });
}

async function drain() {
  try {
    while (queued) {
      const fix = queued;
      queued = undefined;
      await writeFix(fix);
    }
  } catch (e) { failed(e); }
  finally { writing = undefined; }
}

function position(p: GeolocationPosition) {
  const { active } = get();
  if (!active || !release) return;
  const fix: Fix = { at: [p.coords.longitude, p.coords.latitude], time: p.timestamp, accuracy: p.coords.accuracy };
  if (!usable(fix, Date.now(), active.since)) {
    update({ accuracy: undefined, warning: 'Waiting for a recent position within ' + MAX_ERROR + ' m.' });
    return;
  }
  update({ accuracy: Math.round(fix.accuracy), warning: undefined });
  queued = fix;
  if (!writing) writing = drain();
}

export async function startWalk(showPosition: () => (() => void)) {
  const before = get();
  if (before.busy || !before.ready || before.active) return;
  if (!navigator.geolocation || document.hidden) {
    update({ error: 'Open Bushline in a visible tab with location available.' });
    return;
  }
  ++version;
  update({ busy: true, error: undefined, warning: undefined });
  try {
    await claim();
    const saved = await readJournal(true);
    if (before.head?.id !== saved.head?.id || before.head?.revision !== saved.head?.revision) throw new RevisionChanged();
    const head = saved.head ? { ...saved.head, revision: saved.head.revision + 1 } : emptyWalk(newId(), Date.now());
    const history = readPages(head, saved.pages).map((r) => r.line).filter((line) => line.length > 1);
    tail = saved.pages.at(-1) ?? new Float64Array();
    await commit(saved.head, head);
    update({ head, trace: { history, tail: [] }, busy: false, accuracy: undefined });
    if (document.hidden) { releaseLock(); return; }
    update({ active: { since: Date.now(), elapsed: head.activeMs } });
    const stop = observePosition(position, (e) => {
      if (!release) return;
      if (e.code === 1) void pauseWalk('Location is blocked. Allow location for this site and try again.', true);
      else update({ accuracy: undefined, warning: 'Waiting for a position. Try a clearer view of the sky.' });
    });
    release = stop;
    const hide = showPosition();
    release = () => { stop(); hide(); };
  } catch (e) { failed(e); }
}

export async function pauseWalk(reason?: string, dropEmpty = false) {
  const { active, busy } = get();
  if (!active || busy) return;
  stopFeed();
  const now = Date.now();
  update({ busy: true, warning: reason, accuracy: undefined });
  try {
    await writing;
    const { head } = get();
    if (!head || !get().active) return;
    if (dropEmpty && head.fixes === 0) {
      await discard(head);
      reset({ error: reason });
      return;
    }
    const next = { ...head, revision: head.revision + 1, updated: Math.max(head.updated, now),
      activeMs: Math.max(head.activeMs, active.elapsed + now - active.since) };
    await commit(head, next);
    update({ head: next, active: undefined, busy: false });
  } catch (e) { failed(e); }
  finally { releaseLock(); }
}

/** With no name this is an explicitly confirmed discard. Saving the Library entry
 * and clearing the journal are one transaction, including across tabs. */
export async function closeWalk(name?: string) {
  const { active, busy, head } = get();
  if (!head || active || busy) return;
  update({ busy: true, error: undefined });
  try {
    await claim();
    const row = name ? await finish(head, name) : await discard(head);
    tail = new Float64Array();
    reset({});
    return row ?? true;
  } catch (e) { failed(e); }
  finally { releaseLock(); }
}

const hideTab = () => { void pauseWalk('Paused when the tab went out of view. Resume to start a new segment.'); };
document.addEventListener('visibilitychange', () => { if (document.hidden) hideTab(); });
window.addEventListener('pagehide', hideTab);
