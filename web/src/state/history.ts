import { beginPlan, setPoint, usePlan } from '../planner/plan';
import { currentPage, returnDetent, useApp, visit, type Page } from './store';

// Use the browser's Back key to dismiss the photo viewer before leaving its page.
let dismiss: (() => void) | undefined;
export function dismissBeforePage(close: () => void) {
  dismiss = close;
  return () => { if (dismiss === close) dismiss = undefined; };
}

/** Mirror sheet depth in same-document navigation. The browser only holds
 * numbers. Search text, GPX files and private points never enter history.state.
 * Camera updates still replace the hash on the current entry as usual. */
export function observeHistory() {
  if (window.top !== window) return;
  let session = performance.timeOrigin;
  let at = 0, base = 0;
  let pending: number | undefined, internalUrl: string | undefined;
  let applying = false;
  const steps: Page[] = [];
  const tag = () => ({...history.state, bushlineStep:[session,at]});
  const root = () => {
    base = at = useApp.getState().stack.length - 1;
    pending = undefined;
    steps.length = 0;
    session++;
    history.replaceState(tag(),'');
  };

  function sync() {
    if (applying || pending !== undefined) return;
    const {stack} = useApp.getState();
    const to = stack.length - 1;
    if (to < base) root();
    // Pages put in the place of others leave nothing for Forward. Going back
    // under the first of them and pushing it again makes the browser forget.
    const changed = stack.findIndex((p,i) => p !== steps[i]);
    const keep = changed < 0 || steps.length <= to+1 ? to : Math.max(changed-1,base);
    for (let i = 0; i <= to; i++) steps[i] = stack[i];
    if (keep < at) {
      // A sheet's own Back or Close button has already updated the UI.
      pending = keep;
      history.go(keep - at);
    } else if (to > at) {
      steps.length = to+1;
      while (at < to) {
        at++;
        history.pushState(tag(),'');
      }
    }
  }

  function pop(event: PopStateEvent) {
    internalUrl = undefined;
    const mark = event.state?.bushlineStep;
    // New fragment links and entries from a different document have their
    // own camera. Never intercept Back to a page outside this visit.
    if (!Array.isArray(mark) || mark[0] !== session || !steps[mark[1]]) {
      root();
      return;
    }
    internalUrl = location.href;
    const was = at;
    at = mark[1];
    const requested = pending;
    pending = undefined;
    if (at === requested) return sync();

    const app = useApp.getState();
    const {plan,saving} = usePlan.getState();
    const inPlan = currentPage(app).page === 'plan';
    if (was === at+1 && (dismiss || (inPlan && (plan?.selected || saving)))) {
      if (dismiss) dismiss();
      else if (!saving) setPoint();
      sync();
      return;
    }

    const stack = steps.slice(0,at+1);
    // Going forward to a temporary measurement or a lone point must never
    // open the user's route draft in its place.
    const editor = stack.find(p => p.page === 'plan');
    if (editor && !plan) {
      const memory = visit(editor);
      beginPlan({measuring:editor.measuring, last:memory.last});
      memory.last = undefined;
    }
    // A multi-step Forward can cross a discarded import or image editor
    // before reaching a nested page. Do not restore those earlier steps.
    for (let i = was+1; i <= at; i++) {
      if (stack[i].page === 'import') steps[i] = stack[i] = {page:'library'};
      if (stack[i].page === 'align') steps[i] = stack[i] = {page:'personal'};
    }
    applying = true;
    try {
      useApp.setState({stack,detent:returnDetent(stack[at]),selectedTrack:null});
    } finally { applying = false; }
  }

  function camera(event: HashChangeEvent) {
    if (internalUrl !== event.newURL || location.href !== event.newURL) return;
    internalUrl = undefined;
    // Back through sheets should not rewind a pan or an active location fix.
    const url = new URL(location.href);
    url.hash = new URL(event.oldURL).hash;
    history.replaceState(history.state,'',url);
    event.stopImmediatePropagation();
  }

  root();
  sync();
  const off = useApp.subscribe((s,previous) => {
    if (s.stack === previous.stack) return;
    visit(currentPage(previous)).detent = previous.detent;
    try { sync(); } catch {
      // Some embedded or restricted browsers deny history writes.
      off();
      removeEventListener('popstate',pop);
      removeEventListener('hashchange',camera,true);
    }
  });
  addEventListener('popstate',pop);
  addEventListener('hashchange',camera,true);
}
