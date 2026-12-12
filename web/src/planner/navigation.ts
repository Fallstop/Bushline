import type { SearchHit } from '../lib/types';
import { currentPage, useApp, type Page } from '../state/store';
import { beginPlan, editPlan, endPlan, setPoint, usePlan } from './plan';
import type { Track, Waypoint } from './model';
import { stopImport } from './transfer';
import { useLibrary } from './library';

export const asPoint = (hit: SearchHit): Waypoint => ({ at: hit.at, name: hit.name, site: hit.kind === 'hut' || hit.kind === 'campsite' });

function showEditor() {
  const measuring = usePlan.getState().plan?.measuring;
  useApp.setState({ stack: [{ page: 'home' }, { page: 'plan', measuring }], selectedTrack: null, detent: 'peek' });
}

export function startPlan(options: { measuring?: boolean; first?: Waypoint; edit?: Track } = {}) {
  const { resume, saving } = usePlan.getState();
  if (saving) return false;
  if (resume && (options.edit || options.first) && !window.confirm('Replace your unfinished route? Your saved items will stay in the Library.')) return false;
  beginPlan(options);
  showEditor();
  return true;
}

export function showSaved(id: string, replace = false) {
  const page: Page = { page: 'saved', id };
  if (replace) useApp.setState({ stack: [{ page: 'home' }, { page: 'library' }, page], selectedTrack: null, detent: 'half' });
  else useApp.getState().open(page, 'half');
}

export function submitPoint(point: Waypoint) {
  const app = useApp.getState(), page = currentPage(app);
  if (page.page === 'choose' && page.to) {
    if (!startPlan({ first: point })) return;
    editPlan({ op: 'put', point: page.to });
    return;
  }
  if (!usePlan.getState().plan) startPlan();
  editPlan({ op: 'put', point });
  showEditor();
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
    if (usePlan.getState().plan && !next.stack.some((p) => p.page === 'plan')) endPlan();
    const track = useLibrary.getState().opened;
    if (track && !next.stack.some((p) => p.page === 'saved' && p.id === track.id)) useLibrary.setState({ opened: undefined });
  });
}
