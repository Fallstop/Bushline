import { measureLoop } from '../offline/boundary.ts';
import { create } from 'zustand';
import { retained } from './docTrip';
import { openItem } from './library';
import { direct, same, valid, type Leg, type Track, type Waypoint } from './model.ts';
import type { Answer, Ask } from './routing.worker.ts';
import { applyEdit, waypointLimit, type Edit, type History, type Selection, type Step } from './edits.ts';

const KEY = 'bushline-draft-v1';
type Draft = Step & { follow: boolean; name: string; id?: string; guideId?: string; baseUpdated?: number };
export type Plan = Draft & History & { measuring: boolean; selected?: Selection };
type Preview = { points: Waypoint[]; legs: Leg[]; pending: boolean; loop?: ReturnType<typeof measureLoop> };
interface PlanState {
  plan?: Plan;
  resume?: Draft;
  preview?: Preview;
  error?: string;
  saving: boolean;
}
function load(): Draft | undefined {
  try {
    const saved = JSON.parse(localStorage.getItem(KEY) || 'null') as Draft;
    if (saved && Array.isArray(saved.points) && saved.points.length > 0 && saved.points.length <= waypointLimit &&
        saved.points.every((p, i) => Array.isArray(p.at) && valid(p.at) &&
          (p.followIn === undefined || (i > 0 && typeof p.followIn === 'boolean')) && (p.name == null || typeof p.name === 'string')) && typeof saved.name === 'string' &&
        typeof saved.follow === 'boolean') return { ...saved, arriving: saved.points.length === 1 && saved.arriving === true };
  } catch { /* Storage can be blocked in private browsing. */ }
}

export const usePlan = create<PlanState>(() => ({ resume: load(), saving: false }));

/** A point on its own is no route yet, so closing the plan drops it without asking. */
export const worthKeeping = (d?: Draft) => !!d && (d.points.length > 1 || !!d.id);
/** The next point is the other end of this one, so the page says which end it is. A measurement has neither. */
export const hasOneEnd = (p?: Plan) => !!p && p.points.length === 1 && !p.measuring && !p.selected;

// Costs of routing exist only for an active plan. Keys are directed because the walk back can
// have a different way. The current set of legs fits even for the largest manual draft.
const cache = new Map<string, Leg>();
let original: Track | undefined;
let restoring: Promise<Track> | undefined;
let worker: Worker | undefined;
let working: string | undefined;
let timeout: ReturnType<typeof setTimeout> | undefined;
const key = (a: Waypoint, b: Waypoint) => `${a.at}:${a.site ? 1 : 0}/${b.at}:${b.site ? 1 : 0}`;
function stop() {
  clearTimeout(timeout);
  worker?.terminate();
  worker = undefined;
  working = undefined;
}

function answer(pair: string, leg: Leg) {
  if (working !== pair) return;
  clearTimeout(timeout);
  working = undefined;
  cache.set(pair, leg);
  if (cache.size > waypointLimit * 2) cache.delete(cache.keys().next().value!);
  refresh();
}

const router = () => worker ??= new Worker(new URL('./routing.worker.ts', import.meta.url), { type: 'module' });

/** Has the router ready before the first leg is wanted, with the network round the first point read. */
function prepare({ follow, measuring, points }: Plan) {
  if (!follow || measuring) return;
  try {
    const active = router();
    active.onerror = stop;
    if (points.length === 1) active.postMessage({ a: points[0] } satisfies Ask);
  } catch { /* The first leg tries again, and says so. */ }
}

function request(a: Waypoint, b: Waypoint) {
  const pair = key(a, b);
  working = pair;
  function failed() {
    if (working !== pair) return;
    worker?.terminate();
    worker = undefined;
    answer(pair, direct(a.at, b.at, true));
  }
  try {
    const active = router();
    active.onmessage = ({ data }: MessageEvent<Answer>) => { if (active === worker && data.pair) answer(data.pair, data.leg); };
    active.onerror = active.onmessageerror = failed;
    timeout = setTimeout(failed, 25000);
    active.postMessage({ a, b, pair } satisfies Ask);
  } catch { queueMicrotask(failed); }
}

/** Until a real leg arrives draw its dashed chord immediately. Only send missing pairs to the
 * worker, in tap order. Late replies never overwrite a replacement point or undo. */
function refresh() {
  const plan = usePlan.getState().plan;
  if (!plan) return;
  const points = plan.points.slice(), legs: Leg[] = [];
  let firstMissing = -1, keepWorking = false;
  for (let i = 1; i < plan.points.length; i++) {
    const a = plan.points[i-1], b = plan.points[i], pair = key(a,b);
    const follow = b.followIn ?? plan.follow;
    const kept = follow && retained(original, a, b);
    const leg = kept || (follow && cache.get(pair));
    if (leg) {
      // Touch active entries to keep every visible leg ahead of old edits.
      if (!kept) { cache.delete(pair); cache.set(pair, leg); }
      legs.push(leg);
      if (!leg.error) {
        points[i-1] = { ...a, at: leg.runs[0].line[0] };
        points[i] = { ...b, at: leg.runs.at(-1)!.line.at(-1)! };
      }
    } else {
      if (follow && firstMissing < 0) firstMissing = i;
      if (follow && working === pair) keepWorking = true;
      legs.push(direct(a.at, b.at));
    }
  }
  // Pending and failed legs connect the shown points, including already snapped neighbours.
  for (let i = 0; i < legs.length; i++) {
    const leg = legs[i];
    if (leg.runs.length === 1 && leg.runs[0].kind === 'straight' &&
        (!same(leg.runs[0].line[0], points[i].at) || !same(leg.runs[0].line.at(-1)!, points[i+1].at))) {
      legs[i] = direct(points[i].at, points[i+1].at, leg.error);
    }
  }
  const loop = plan.measuring && !plan.follow && points.length > 3 && !points.some(p => p.followIn) &&
    same(points[0].at, points.at(-1)!.at) ? measureLoop(points.slice(0,-1).map(p => p.at)) : undefined;
  usePlan.setState({ preview: { points, legs, pending: !!restoring || firstMissing >= 0, loop } });
  if (working && !keepWorking) {
    clearTimeout(timeout);
    working = undefined;
    worker?.postMessage({} satisfies Ask);
  }
  if (working) return;
  if (firstMissing >= 0 && !restoring) request(plan.points[firstMissing-1], plan.points[firstMissing]);
  else prepare(plan);
}

function checkpoint(plan: Plan) {
  if (plan.measuring) return;
  const { points, arriving, name, id, guideId, baseUpdated, follow } = plan;
  const draft = { points, arriving, name, id, guideId, baseUpdated, follow };
  usePlan.setState({ resume: points.length ? draft : undefined });
  try {
    if (points.length) localStorage.setItem(KEY, JSON.stringify(draft));
    else localStorage.removeItem(KEY);
  } catch { usePlan.setState({ error: 'This browser couldn’t keep a draft. Export before closing this tab.' }); }
}

/** Resume a draft unless the caller has already asked to discard it. What a plan had that isn't kept as one comes as `last`. */
export function beginPlan(options: { measuring?: boolean; first?: Waypoint; edit?: Track; last?: Draft } = {}) {
  const { measuring = false, first, edit, last } = options;
  const { plan: active, resume } = usePlan.getState();
  if (active && active.measuring === measuring && !first && !edit) { refresh(); return; }
  stop();
  cache.clear();
  const draft = last ?? (!first && !measuring && !edit ? resume : undefined);
  const plan: Plan = { past: [], future: [], measuring, arriving: draft?.arriving, id: edit?.id ?? draft?.id,
    guideId: edit?.guideId ?? draft?.guideId,
    baseUpdated: edit?.updated ?? draft?.baseUpdated,
    points: edit?.points.map((p,anchor) => ({ ...p, anchor })) ?? draft?.points ?? (first ? [first] : []),
    name: edit?.name ?? draft?.name ?? '', follow: edit?.follow ?? draft?.follow ?? !measuring };
  original = edit;
  restoring = undefined;
  if (draft?.id) {
    const read = restoring = openItem(draft.id);
    const settle = (track?: Track) => {
      if (read !== restoring) return;
      restoring = undefined;
      if (track && track.updated === draft.baseUpdated) original = track;
      else usePlan.setState({ error: 'The original route is unavailable or changed. Check the new line before saving a copy.' });
      refresh();
    };
    void read.then(settle, () => settle());
  }
  usePlan.setState({ plan, error: undefined, saving: false });
  checkpoint(plan);
  refresh();
}

export function setPoint(selection?: Selection) {
  const { plan, saving } = usePlan.getState();
  if (plan && !saving) usePlan.setState({ plan: { ...plan, selected: selection }, error: undefined });
}

export function editPlan(edit: Edit) {
  const { plan, saving } = usePlan.getState();
  if (!plan || saving) return;
  const result = applyEdit(plan, edit, plan.selected);
  if (result === plan) {
    if (edit.op === 'put') usePlan.setState({ error: plan.points.length >= waypointLimit ?
      `A plan holds up to ${waypointLimit} points.` : hasOneEnd(plan) && plan.arriving ? 'Choose a different start.' : 'Choose a different point.' });
    return;
  }
  const next = { ...plan, ...result, arriving: !plan.measuring && result.arriving, selected: undefined };
  usePlan.setState({ plan: next, error: undefined });
  checkpoint(next);
  refresh();
}

export function amend(change: Partial<Pick<Plan, 'follow' | 'name' | 'measuring'>>) {
  const { plan, saving } = usePlan.getState();
  if (!plan || saving) return;
  const next = { ...plan, ...change };
  usePlan.setState({ plan: next, error: undefined });
  checkpoint(next);
  if (next.follow !== plan.follow) refresh();
}

export function retryLegs() {
  if (!usePlan.getState().plan) return;
  for (const [id, leg] of cache) if (leg.error) cache.delete(id);
  refresh();
}

export function endPlan(discard = false) {
  const { plan, resume } = usePlan.getState();
  if (discard && !plan?.measuring) {
    try { localStorage.removeItem(KEY); } catch { /* The current session can still close. */ }
  }
  stop();
  cache.clear();
  restoring = undefined;
  original = undefined;
  usePlan.setState({ plan: undefined, preview: undefined, saving: false, error: undefined,
    resume: discard && !plan?.measuring ? undefined : resume });
}
