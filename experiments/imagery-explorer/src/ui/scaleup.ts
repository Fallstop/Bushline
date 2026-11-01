import type { Benchmark, Estimate, QuantityKey, Scenario, SideSource } from '../data/types';
import * as f from '../data/format';
import type { Side } from '../state';
import { h } from './dom';

const ROWS: Array<[QuantityKey, string, (n: number) => string]> = [
  ['bytes', 'Encoded size', f.bytes],
  ['processingSeconds', 'Processing, 4-worker wall', f.seconds],
  ['encodeTaskSeconds', 'Encode task sum (not parallel)', f.seconds],
  ['tileCount', 'Tiles (expected, fractional)', (n) => f.count(Math.round(n))],
];

export function scopeTag(e: Estimate | undefined): string {
  if (!e) return 'No estimate';
  return e.baseOnly === true ? 'Base layer only' : e.baseOnly === false ? 'Includes overviews' : 'Scope not stated in data';
}

function cell(sc: Scenario | null, key: QuantityKey, fmt: (n: number) => string): HTMLElement {
  const r = sc?.[key] ?? null;
  return h('td', { class: 'est' },
    h('span', { class: 'est-c' }, f.est(r, fmt)),
    r && r.min !== r.max ? h('span', { class: 'est-r' }, f.estRange(r, fmt)) : null);
}

function block(title: string, area: number | null, sides: Array<[Side, Estimate | undefined]>, pick: (e?: Estimate) => Scenario | null): HTMLElement[] {
  const head = h('tr', { class: 'est-head' }, h('th', { scope: 'rowgroup', colspan: sides.length + 1 }, title, area ? h('span', { class: 'est-area' }, `${f.count(area)} km² valid imagery`) : null));
  const rows = ROWS.map(([key, label, fmt]) => h('tr', {}, h('th', { scope: 'row' }, label), ...sides.map(([, e]) => cell(pick(e), key, fmt))));
  return [head, ...rows];
}

/** Scale-up scenarios for the two sides, clearly marked as estimates. */
export function renderScaleup(b: Benchmark, src: Record<Side, SideSource>): HTMLElement {
  const sides = (['a', 'b'] as const).filter((s) => src[s].kind === 'mode');
  const wrap = h('section', { class: 'scaleup', 'aria-labelledby': 'scaleup-h' });
  const est = (s: Side) => { const v = src[s]; return v.kind === 'mode' ? b.estimates.get(v.mode.id) : undefined; };
  const tags = [...new Set(sides.map((s) => scopeTag(est(s))))];
  wrap.append(h('h3', { id: 'scaleup-h', class: 'sec-h' }, h('span', { class: 'tag-est' }, 'EST'), 'Scale-up scenarios', h('span', { class: 'scope' }, tags.join(' / ') || 'Base layer only')));
  if (!sides.length) {
    wrap.append(h('p', { class: 'empty' }, 'Both sides show the original reference. Choose an encoded mode on A or B to see its scale-up scenario.'));
    return wrap;
  }
  if (!b.estimates.size) {
    wrap.append(h('p', { class: 'empty' }, 'This benchmark bundle contains no estimates.'));
    return wrap;
  }
  const cols: Array<[Side, Estimate | undefined]> = sides.map((s) => [s, est(s)]);
  const park = cols.find(([, e]) => e?.park?.areaKm2)?.[1]?.park?.areaKm2 ?? null;
  const nz = cols.find(([, e]) => e?.national?.areaKm2)?.[1]?.national?.areaKm2 ?? null;
  const table = h('table', { class: 'est-table' },
    h('thead', {}, h('tr', {}, h('td', {}), ...cols.map(([s]) => {
      const v = src[s];
      return h('th', { scope: 'col', class: `col-${s}` }, h('span', { class: `letter letter-${s}` }, s.toUpperCase()), v.kind === 'mode' ? `${f.modeTitle(v.mode)} · ${f.metres(v.mode.resolutionM)} · ${v.mode.tileSize}` : '');
    }))),
    h('tbody', {}, ...block('Whole Abel Tasman park', park, cols, (e) => e?.park ?? null)),
    h('tbody', {}, ...block('Illustrative NZ scenario', nz, cols, (e) => e?.national ?? null)),
  );
  wrap.append(h('div', { class: 'scroll-x' }, table), h('ul', { class: 'notes' },
    h('li', {}, 'Central value = pooled measured quantity ÷ pooled valid km², × target area. The small range is the minimum–maximum of the three per-scene rates: scene variability, not a confidence interval.'),
    h('li', {}, 'Processing scales the measured four-worker batch throughput, which includes decode, verification, hashing and checkpoints. Encode task sum adds per-tile elapsed times; it is not parallel completion time.'),
    h('li', {}, 'NZ is a same-sample scaling of three scenes to a hypothetical 268,000 km². It is not a representative prediction and does not imply 0.25 m imagery exists nationwide.'),
    h('li', {}, 'Excluded: source downloads, preprocessing, overviews/pyramids, indexes, reference PNGs and network transfer. Transparent coast is park-mask exclusion, not missing imagery; its tile cost is included per valid km².'),
  ));
  return wrap;
}
