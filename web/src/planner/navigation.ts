import type { SearchHit } from '../lib/types';
import { currentPage, useApp, visit, type Page } from '../state/store';
import { beginPlan, editPlan, endPlan, setPoint, usePlan, worthKeeping } from './plan';
import { MY_LOCATION, same, type Track, type Waypoint } from './model';
import type { Step } from './edits';
import { stopImport } from './transfer';
import { useLibrary } from './library';

export const asPoint = (hit: SearchHit): Waypoint => ({ at: hit.at, name: hit.name, site: hit.kind === 'hut' || hit.kind === 'campsite' });

function showEditor(under: Page[]) {
  const measuring = usePlan.getState().plan?.measuring;
  useApp.setState({ stack: [...under, { page: 'plan', measuring }], selectedTrack: null, detent: 'peek' });
}

const underPlan = () => {
  const { stack } = useApp.getState();
  return stack.slice(0, stack.findIndex((p) => p.page === 'plan'));
};

export function startPlan(options: { measuring?: boolean; first?: Waypoint; edit?: Track } = {}) {
  const { resume, saving } = usePlan.getState();
  if (saving) return false;
  if (worthKeeping(resume) && (options.edit || options.first) && !window.confirm('Replace your unfinished route? Your saved items will stay in the Library.')) return false;
  beginPlan(options);
  // One begun from a place goes back to its page. What was under a plan that this replaces goes with that plan.
  const { stack } = useApp.getState(), old = stack.findIndex((p) => p.page === 'plan');
  showEditor(options.first ? [stack[0], ...stack.slice(Math.max(old, 0) + 1)].filter((p) => p.page !== 'choose') : [{ page: 'home' }]);
  return true;
}

/** "From Mueller Hut", or "To" it. A pin has the name its page gave it, and a point tapped on the map has only its number. */
export function endTitle({ points: [point], arriving }: Step) {
  const under = underPlan().at(-1);
  const pin = under?.page === 'place' && same(under.hit.at, point.at) && /^(Dropped|Shared) pin$/.test(under.hit.name) ?
    under.hit.name.toLowerCase() : 'point 1';
  return `${arriving ? 'To' : 'From'} ${point.name === MY_LOCATION ? 'my location' : point.name ?? pin}`;
}

/**
 * The next point tapped on the map is shown together with the first, which can be far from what the map shows.
 * A plan drawn by hand leaves the map under the finger.
 */
export const showsBothEnds = () => {
  const { plan } = usePlan.getState();
  return plan?.points.length === 1 && !plan.measuring && plan.selected?.mode !== 'move' && underPlan().length > 1;
};

export function showSaved(id: string, replace = false) {
  const page: Page = { page: 'saved', id };
  if (replace) useApp.setState({ stack: [{ page: 'home' }, { page: 'library' }, page], selectedTrack: null, detent: 'half' });
  else useApp.getState().open(page, 'half');
}

export function submitPoint(point: Waypoint) {
  const { stack } = useApp.getState(), begun = !!usePlan.getState().plan;
  if (!begun) beginPlan();
  editPlan({ op: 'put', point });
  showEditor(begun ? underPlan() : stack.filter((p) => p.page !== 'choose'));
}

export function goBack() {
  const app = useApp.getState(), page = currentPage(app);
  const { plan, saving } = usePlan.getState();
  if (page.page === 'plan' && (saving || plan?.selected)) return setPoint();
  if (app.stack.length > 1) app.back();
  else app.setDetent('peek');
}

// Keep the line under the layers and search sheets. Drop worker memory and full geometry when
// leaving the corresponding stack, even via the global close button.
export function observeTrips() {
  return useApp.subscribe((next, previous) => {
    if (next.stack === previous.stack) return;
    if (previous.stack.some((p) => p.page === 'import') && !next.stack.some((p) => p.page === 'import')) stopImport();
    const { plan } = usePlan.getState(), left = previous.stack.find((p) => p.page === 'plan');
    if (plan && left && !next.stack.some((p) => p.page === 'plan')) {
      const lone = !plan.measuring && !worthKeeping(plan);
      // Forward finds these in this tab's visit. Closing the plan's own page drops a lone point, closing one above it does not.
      if (lone || plan.measuring) visit(left).last = { points: plan.points, arriving: plan.arriving, follow: plan.follow, name: plan.name };
      endPlan(lone && currentPage(previous) === left);
    }
    const track = useLibrary.getState().opened;
    if (track && !next.stack.some((p) => p.page === 'saved' && p.id === track.id)) useLibrary.setState({ opened: undefined });
  });
}
