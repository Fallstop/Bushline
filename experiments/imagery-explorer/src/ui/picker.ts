import type { Benchmark, Mode, Section, SideSource } from '../data/types';
import { REFERENCE_ID } from '../data/types';
import { axesOf, nearestMode, resultFor, sortedNums, uniq, type Axes } from '../data/model';
import * as f from '../data/format';
import type { Side } from '../state';
import { h } from './dom';

export interface PickerActions {
  pick(side: Side, id: string): void;
  swap(): void;
  close(): void;
}

/** Same-variant mode for another codec whose measured size here is closest. */
function closestBySize(b: Benchmark, sec: Section, from: Mode | null, codec: string): Mode | null {
  const pool = b.modes.filter((m) => m.codec === codec && m.group === 'core');
  if (!pool.length) return b.modes.find((m) => m.codec === codec) ?? null;
  if (!from) return pool.find((m) => m.resolutionM === sec.nativeResolutionM && m.tileSize === 1024) ?? pool[0];
  const same = pool.filter((m) => m.resolutionM === from.resolutionM && m.tileSize === from.tileSize);
  const cands = same.length ? same : pool;
  const target = resultFor(b, sec.id, from.id)?.bytes;
  if (target == null) return nearestMode(cands, { ...axesOf(from), codec, variant: axesOf(cands[0]).variant }, 'codec');
  let best = cands[0], bestD = Infinity;
  for (const m of cands) {
    const v = resultFor(b, sec.id, m.id)?.bytes;
    if (v == null) continue;
    const d = Math.abs(Math.log(v / target));
    if (d < bestD) { best = m; bestD = d; }
  }
  return best;
}

function chip(label: string, sub: string | null, pressed: boolean, onClick: () => void, title?: string): HTMLButtonElement {
  const btn = h('button', { type: 'button', class: 'chip', 'aria-pressed': String(pressed), title }, h('span', { class: 'chip-v' }, label), sub ? h('span', { class: 'chip-s' }, sub) : null);
  btn.addEventListener('click', onClick);
  return btn;
}

function group(label: string, note: string | null, ...chips: HTMLElement[]): HTMLElement {
  const id = `pg-${label.replace(/\W+/g, '').toLowerCase()}`;
  return h('div', { class: 'pgroup', role: 'group', 'aria-labelledby': id },
    h('div', { class: 'plabel', id }, label, note ? h('span', { class: 'pnote' }, note) : null),
    h('div', { class: 'chips' }, ...chips));
}

export function renderPicker(el: HTMLElement, side: Side, b: Benchmark, sec: Section, src: SideSource, act: PickerActions): void {
  const L = side.toUpperCase();
  const cur = src.kind === 'mode' ? src.mode : null;
  const codecs = uniq(b.modes.map((m) => m.codec));
  const size = (m: Mode | null) => (m ? f.bytes(resultFor(b, sec.id, m.id)?.bytes) : null);

  const sourceChips = [
    ...codecs.map((c) => chip(f.codecName(c), null, cur?.codec === c, () => {
      if (cur?.codec === c) return;
      const m = closestBySize(b, sec, cur, c);
      if (m) act.pick(side, m.id);
    })),
    chip('Original', 'lossless PNG', src.kind === 'reference', () => act.pick(side, REFERENCE_ID)),
  ];

  const kids: HTMLElement[] = [
    h('div', { class: 'phead' },
      h('span', { class: `letter letter-${side}` }, L),
      h('h2', { class: 'ptitle', id: 'picker-title' }, `Imagery for side ${L}`),
      (() => { const s = h('button', { type: 'button', class: 'pbtn' }, 'Swap A and B'); s.addEventListener('click', act.swap); return s; })(),
      (() => { const c = h('button', { type: 'button', class: 'pbtn pclose', 'aria-label': 'Close' }, 'Close'); c.addEventListener('click', act.close); return c; })(),
    ),
    group('Source', null, ...sourceChips),
  ];

  if (cur) {
    const pool = b.modes.filter((m) => m.codec === cur.codec);
    const ax = axesOf(cur);
    // A value's size label is shown only when an exact match on the other axes exists.
    const exact = (k: keyof Axes, v: number | string) => pool.find((m) => {
      const a = axesOf(m);
      return (Object.keys(ax) as Array<keyof Axes>).every((key) => (key === k ? a[key] === v : a[key] === ax[key]));
    }) ?? null;
    const choose = (k: keyof Axes, v: number | string) => {
      const m = exact(k, v) ?? nearestMode(pool, { ...ax, [k]: v }, k);
      if (m) act.pick(side, m.id);
    };
    const qs = sortedNums(pool.map((m) => m.quality));
    const rs = sortedNums(pool.map((m) => m.resolutionM));
    const ts = sortedNums(pool.map((m) => m.tileSize));
    const vs = uniq(pool.map((m) => axesOf(m).variant));
    kids.push(
      group('Quality', `${f.codecName(cur.codec)} scale; not comparable across codecs`,
        ...qs.map((q) => chip(`q${q}`, size(exact('quality', q)), q === cur.quality, () => choose('quality', q)))),
      group('Pixel spacing', null,
        ...rs.map((r) => chip(f.metres(r), size(exact('resolutionM', r)), r === cur.resolutionM, () => choose('resolutionM', r)))),
      group('Tile size', null,
        ...ts.map((t) => chip(`${t} px`, size(exact('tileSize', t)), t === cur.tileSize, () => choose('tileSize', t), `${f.metres(t * cur.resolutionM)} of ground per tile at this spacing`))),
    );
    if (vs.length > 1) {
      kids.push(group('Encoder', 'probes exist at 1024 px only',
        ...vs.map((v) => {
          const [grp, note] = v.split('|');
          return chip(grp === 'core' ? 'Core' : 'Probe', note, v === ax.variant, () => choose('variant', v));
        })));
    }
    const r = resultFor(b, sec.id, cur.id);
    kids.push(h('p', { class: 'pfoot' },
      r ? `${sec.label}: ${f.bytes(r.bytes)} measured in ${f.count(r.tileCount)} tiles, RMSE ${f.fixed(r.rgbRmse)} against the same-resolution source.` : `${sec.label}: no measured result for this mode.`));
  } else {
    kids.push(h('p', { class: 'pfoot' }, `Lossless PNG tiles of the ${f.metres(sec.nativeResolutionM)} source, with the same park mask. This is the reference every mode is measured against.`));
  }

  el.replaceChildren(...kids);
  el.dataset.side = side;
  el.setAttribute('aria-labelledby', 'picker-title');
}
