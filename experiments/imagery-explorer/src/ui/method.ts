import type { Benchmark } from '../data/types';
import * as f from '../data/format';
import { h } from './dom';

type Obj = Record<string, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === 'object' && v !== null && !Array.isArray(v);
const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
const text = (v: unknown): string => (v === null || v === undefined ? '—' : typeof v === 'object' ? JSON.stringify(v) : String(v));

export interface DecodeRun { label: string; text: string }

export interface MethodOpts {
  decode: DecodeRun[] | null;
  decoding: boolean;
  measure(): void;
}

function dl(rows: Array<[string, string]>): HTMLElement {
  return h('dl', { class: 'kv' }, ...rows.flatMap(([k, v]) => [h('dt', {}, k), h('dd', {}, v)]));
}

function list(title: string, v: unknown): HTMLElement | null {
  const items = Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : typeof v === 'string' ? [v] : [];
  if (!items.length) return null;
  return h('section', {}, h('h3', { class: 'sec-h' }, title), h('ul', { class: 'notes' }, ...items.map((i) => h('li', {}, i))));
}

function load(v: unknown): string {
  return Array.isArray(v) && v.every((x) => typeof x === 'number') ? v.map((x: number) => x.toFixed(2)).join(' / ') : '—';
}

export function renderMethod(b: Benchmark, o: MethodOpts): HTMLElement {
  const m = b.meta;
  const hw = isObj(m.hardware) ? m.hardware : {};
  const rt = isObj(m.runtime) ? m.runtime : {};
  const mem = num(hw.totalMemoryBytes);
  const rss = num(m.workerPeakRssKiB);

  const machine: Array<[string, string]> = [
    ['CPU', text(hw.cpu)],
    ['Logical CPUs', text(hw.logicalCpus)],
    ['Memory', mem ? `${(mem / 2 ** 30).toFixed(1)} GiB` : '—'],
    ['System', text(hw.system)],
    ['Workers', `${text(m.workerCount)} processes, ${text(m.codecThreadsPerWorker)} codec thread each`],
  ];
  const timings: Array<[string, string]> = [
    ['Processing wall', f.seconds(num(m.processingWallS))],
    ['Batch walls, summed', f.seconds(num(m.batchWallSumS))],
    ['Preparation', f.seconds(num(m.preparationWallS))],
    ['Source hash checks', f.seconds(num(m.sourceHashVerificationS))],
    ['Peak worker RSS', rss ? `${(rss / 1024).toFixed(0)} MiB (one worker, not total)` : '—'],
    ['Load average at start → end', `${load(m.loadAverageStart)} → ${load(m.loadAverageEnd)}`],
  ];

  const decodeBtn = h('button', { type: 'button', class: 'pbtn', disabled: o.decoding }, o.decoding ? 'Timing…' : 'Time decoding in this browser');
  decodeBtn.addEventListener('click', o.measure);

  return h('div', { class: 'method' },
    h('section', {}, h('h3', { class: 'sec-h' }, 'Benchmark machine'), dl(machine)),
    h('section', {}, h('h3', { class: 'sec-h' }, 'Runtime'), dl(Object.entries(rt).map(([k, v]) => [k, text(v)]))),
    h('section', {}, h('h3', { class: 'sec-h' }, 'Whole-run timings'), dl(timings)),
    list('Method', m.methodology),
    list('Estimate assumptions', m.estimateAssumptions),
    list('Limitations', m.limitations),
    h('section', { class: 'decode' },
      h('h3', { class: 'sec-h' }, h('span', { class: 'tag-local' }, 'THIS DEVICE'), 'Browser decode timing'),
      h('p', { class: 'note' }, 'Decodes up to six already-loaded tiles per side with createImageBitmap, three times each, in this browser on this device. Results depend on the browser, device, load and temperature. They are not comparable with the benchmark machine\'s decode sums and are not saved or shared.'),
      decodeBtn,
      h('div', { class: 'decode-out', role: 'status', 'aria-live': 'polite' },
        ...(o.decode ?? []).map((r) => h('p', {}, h('strong', {}, r.label), ' ', r.text)))),
    h('section', {}, h('h3', { class: 'sec-h' }, 'Sources and credit'),
      h('p', {}, b.attribution || 'This bundle has no attribution text.'),
      h('ul', { class: 'notes' }, ...b.sources.map((s) => h('li', {}, h('a', { href: s.url, rel: 'noopener', target: '_blank' }, s.title))))),
    b.warnings.length ? h('section', {}, h('h3', { class: 'sec-h' }, 'Data notices'), h('ul', { class: 'notes' }, ...b.warnings.map((w) => h('li', {}, w)))) : null,
    h('p', { class: 'note' }, `Bundle generated ${b.generatedAt || 'at an unstated time'}; schema version ${b.schemaVersion}.`),
  );
}
