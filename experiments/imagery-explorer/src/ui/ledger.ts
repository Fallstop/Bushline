import type { Benchmark, Section, SideSource } from '../data/types';
import { sortedNums } from '../data/model';
import * as f from '../data/format';
import type { AppState, ChartY, LedgerTab, Side } from '../state';
import { renderChart, Y_METRICS } from './chart';
import { renderTable } from './table';
import { renderScaleup } from './scaleup';
import { renderMethod, type MethodOpts } from './method';
import { h } from './dom';

export interface LedgerActions {
  set(patch: Partial<AppState>): void;
  pick(modeId: string): void;
  method: MethodOpts;
}

function seg<T extends string | number>(label: string, opts: Array<[T, string]>, cur: T, on: (v: T) => void): HTMLElement {
  return h('div', { class: 'lseg', role: 'group', 'aria-label': label },
    h('span', { class: 'lseg-l' }, label),
    ...opts.map(([v, text]) => {
      const b = h('button', { type: 'button', 'aria-pressed': String(v === cur) }, text);
      b.addEventListener('click', () => on(v));
      return b;
    }));
}

const TABS: Array<[LedgerTab, string]> = [['chart', 'Chart'], ['table', 'Table'], ['method', 'Method']];

export function renderLedger(el: HTMLElement, b: Benchmark, sec: Section, st: AppState, src: Record<Side, SideSource>, act: LedgerActions): void {
  const tab = st.ledger ?? 'chart';
  const selected: Partial<Record<Side, string>> = {};
  for (const s of ['a', 'b'] as const) { const v = src[s]; if (v.kind === 'mode') selected[s] = v.mode.id; }

  const tabs = h('div', { class: 'tabs', role: 'tablist', 'aria-label': 'Ledger views' }, ...TABS.map(([id, label]) => {
    const t = h('button', { type: 'button', role: 'tab', id: `tab-${id}`, 'aria-selected': String(id === tab), 'aria-controls': 'ledger-body', tabindex: id === tab ? '0' : '-1' }, label);
    t.addEventListener('click', () => act.set({ ledger: id }));
    t.addEventListener('keydown', (e) => {
      const i = TABS.findIndex(([x]) => x === id);
      const d = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
      if (!d) return;
      e.preventDefault();
      const next = TABS[(i + d + TABS.length) % TABS.length][0];
      // The render's focus restoration must capture the intended tab.
      el.querySelector<HTMLElement>(`#tab-${next}`)?.focus({ preventScroll: true });
      act.set({ ledger: next });
    });
    return t;
  }));
  const close = h('button', { type: 'button', class: 'pbtn', 'aria-label': 'Close ledger' }, 'Close');
  close.addEventListener('click', () => act.set({ ledger: null }));

  const assign = tab === 'method' ? null : seg<Side>('Selecting sets side', [['a', 'A'], ['b', 'B']], st.assign, (v) => act.set({ assign: v }));
  if (assign) assign.classList.add('assign');

  const body = h('div', { class: 'ledger-body', id: 'ledger-body', role: 'tabpanel', 'aria-labelledby': `tab-${tab}` });
  if (tab === 'chart') {
    const a = src.a.kind === 'mode' ? src.a.mode : null;
    const tile = st.chartTile ?? a?.tileSize ?? 1024;
    const res = st.chartRes ?? a?.resolutionM ?? sec.nativeResolutionM;
    const tiles = sortedNums(b.modes.map((m) => m.tileSize));
    const ress = sortedNums(b.modes.map((m) => m.resolutionM));
    body.append(
      h('div', { class: 'filters' },
        seg<ChartY>('Plot', (Object.keys(Y_METRICS) as ChartY[]).map((k) => [k, Y_METRICS[k].label]), st.chartY, (v) => act.set({ chartY: v })),
        seg<number>('Pixels', ress.map((r) => [r, f.metres(r)]), res, (v) => act.set({ chartRes: v })),
        seg<number>('Tiles', tiles.map((t) => [t, String(t)]), tile, (v) => act.set({ chartTile: v }))),
      renderChart(b, sec, { y: st.chartY, tile, res, selected, pick: act.pick }),
      renderScaleup(b, src),
    );
  } else if (tab === 'table') {
    body.append(renderTable(b, sec, { sort: st.sort, desc: st.desc, selected, assign: st.assign, pick: act.pick, setSort: (k, d) => act.set({ sort: k, desc: d }) }));
  } else {
    body.append(renderMethod(b, act.method));
  }

  el.replaceChildren(
    h('header', { class: 'ledger-head' },
      h('h2', { class: 'ledger-title' }, 'Ledger', h('span', { class: 'ledger-scene' }, sec.label)),
      close),
    h('div', { class: 'ledger-ctl' }, tabs, assign),
    body,
  );
}
