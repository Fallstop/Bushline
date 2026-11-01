import type { Benchmark, Section } from '../data/types';
import { COLUMNS, modeOrder } from '../data/columns';
import * as f from '../data/format';
import type { Side } from '../state';
import { h } from './dom';

export interface TableOpts {
  sort: string;
  desc: boolean;
  selected: Partial<Record<Side, string>>;
  assign: Side;
  setSort(key: string, desc: boolean): void;
  pick(modeId: string): void;
}

/** Every mode for the scene; rows assign to the active side. Nulls always sort last. */
export function renderTable(b: Benchmark, sec: Section, o: TableOpts): HTMLElement {
  const col = COLUMNS.find((c) => c.key === o.sort) ?? COLUMNS[1];
  const rows = [...b.modes].sort((a, c) => {
    if (col.kind === 'mode') return (o.desc ? -1 : 1) * modeOrder(a, c);
    const va = col.value(b, sec.id, a), vc = col.value(b, sec.id, c);
    if (va === null && vc === null) return modeOrder(a, c);
    if (va === null) return 1;
    if (vc === null) return -1;
    return (o.desc ? vc - va : va - vc) || modeOrder(a, c);
  });

  const head = h('tr', {}, ...COLUMNS.map((c) => {
    const active = c.key === col.key;
    const btn = h('button', { type: 'button', class: 'sort', title: c.title },
      h('span', { class: 'th-l' }, c.kind === 'estimate' ? h('span', { class: 'tag-est' }, 'EST') : null, c.label),
      h('span', { class: 'th-s' }, c.sub),
      active ? h('span', { class: `th-dir ${o.desc ? 'desc' : 'asc'}`, 'aria-hidden': 'true' }) : null);
    btn.addEventListener('click', () => o.setSort(c.key, active ? !o.desc : false));
    return h('th', { scope: 'col', class: `th-${c.kind}`, 'aria-sort': active ? (o.desc ? 'descending' : 'ascending') : 'none' }, btn);
  }));

  const body = rows.map((m) => {
    const tags = (['a', 'b'] as const).filter((s) => o.selected[s] === m.id);
    const pickBtn = h('button', { type: 'button', class: 'row-pick', 'aria-label': `Show ${f.modeTitle(m)}, ${f.metres(m.resolutionM)}, ${m.tileSize} px tiles on side ${o.assign.toUpperCase()}` },
      ...tags.map((s) => h('span', { class: `letter letter-${s}` }, s.toUpperCase())),
      h('span', { class: 'row-mode' }, COLUMNS[0].text(b, sec.id, m)),
      m.group !== 'core' ? h('span', { class: 'probe' }, f.encoderNote(m)) : null);
    pickBtn.addEventListener('click', () => o.pick(m.id));
    return h('tr', { class: tags.map((s) => `row-${s}`).join(' '), 'data-mode': m.id },
      h('th', { scope: 'row' }, pickBtn),
      ...COLUMNS.slice(1).map((c) => {
        const r = c.range?.(b, m);
        return h('td', { class: `td-${c.kind}`, title: r ? `Scene range ${f.estRange(r, c.key.endsWith('Bytes') ? f.bytes : f.seconds)}` : undefined }, c.text(b, sec.id, m));
      }));
  });

  return h('div', { class: 'table-wrap' },
    h('div', { class: 'scroll-x', tabindex: '0', role: 'region', 'aria-label': `All ${rows.length} modes for ${sec.label}` },
      h('table', { class: 'modes' },
        h('caption', { class: 'vh' }, `Measurements for ${sec.label}, sorted by ${col.label}. Columns marked EST are base-layer scale-up estimates.`),
        h('thead', {}, head),
        h('tbody', {}, ...body))),
    h('p', { class: 'note' }, 'Measured columns are this scene only. EST columns pool all three scenes and are base layer only; hover a value for its scene range. A 0.5 m, 2048 px scene is a single tile, so its batch wall used one worker.'));
}
