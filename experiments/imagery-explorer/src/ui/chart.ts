import type { Benchmark, Mode, Section } from '../data/types';
import { resultFor } from '../data/model';
import * as f from '../data/format';
import type { ChartY, Side } from '../state';
import { h, s } from './dom';

export interface ChartOpts {
  y: ChartY;
  tile: number;
  res: number;
  selected: Partial<Record<Side, string>>;
  pick(modeId: string): void;
}

export const Y_METRICS: Record<ChartY, { label: string; axis: string; fmt: (n: number) => string; note: string }> = {
  rgbRmse: { label: 'RMSE', axis: 'RMSE vs same-res source', fmt: (n) => n.toFixed(1), note: 'RMSE is measured against the same-resolution source and is not a perceptual score. At 0.5 m it excludes the detail lost by halving the pixel spacing, so a 0.5 m point is not "better" than a 0.25 m point with higher RMSE.' },
  encodeSumS: { label: 'Encode', axis: 'Encode task sum', fmt: f.seconds, note: 'Sum of per-tile encode elapsed times on the benchmark machine. Not CPU time and not wall time.' },
  decodeSumS: { label: 'Decode', axis: 'Decode task sum', fmt: f.seconds, note: 'Sum of per-tile decode elapsed times with dav1d / libwebp on the benchmark machine, not this browser.' },
  wallS: { label: 'Wall', axis: 'Batch wall, 4 workers', fmt: f.seconds, note: 'Measured elapsed time for the four-worker batch, including decode, verification, hashing and checkpoints. A scene with one tile uses only one worker.' },
};

const W = 420, H = 270, M = { l: 46, r: 14, t: 14, b: 40 };

function logTicks(lo: number, hi: number): number[] {
  const out: number[] = [];
  for (let p = Math.floor(Math.log10(lo)); p <= Math.ceil(Math.log10(hi)); p++) {
    for (const m of [1, 2, 5]) {
      const v = m * 10 ** p;
      if (v >= lo && v <= hi) out.push(v);
    }
  }
  return out;
}

function linTicks(hi: number): number[] {
  const step = 10 ** Math.floor(Math.log10(hi / 4));
  const n = hi / step;
  const st = n > 20 ? step * 5 : n > 8 ? step * 2 : step;
  const out: number[] = [];
  for (let v = 0; v <= hi + 1e-9; v += st) out.push(v);
  return out;
}

function shape(m: Mode, x: number, y: number): SVGElement {
  const hollow = m.group !== 'core';
  const cls = `pt pt-${m.codec}${hollow ? ' pt-probe' : ''}`;
  if (hollow) return s('path', { class: cls, d: `M${x} ${y - 6}L${x + 6} ${y}L${x} ${y + 6}L${x - 6} ${y}Z` });
  if (m.codec === 'webp') return s('rect', { class: cls, x: x - 4.5, y: y - 4.5, width: 9, height: 9 });
  return s('circle', { class: cls, cx: x, cy: y, r: 5 });
}

export function renderChart(b: Benchmark, sec: Section, o: ChartOpts): HTMLElement {
  const metric = Y_METRICS[o.y];
  const modes = b.modes.filter((m) => m.tileSize === o.tile && m.resolutionM === o.res);
  const pts = modes.map((m) => {
    const r = resultFor(b, sec.id, m.id);
    return { m, x: r?.bytes ?? null, y: (r?.[o.y] as number | null | undefined) ?? null };
  }).filter((p): p is { m: Mode; x: number; y: number } => p.x !== null && p.x > 0 && p.y !== null);
  const skipped = modes.length - pts.length;

  const wrap = h('figure', { class: 'chart' });
  if (!pts.length) {
    wrap.append(h('p', { class: 'empty' }, 'No measured results for this tile size and pixel spacing in this scene.'));
    return wrap;
  }
  const xs = pts.map((p) => p.x), ys = pts.map((p) => p.y);
  const x0 = Math.min(...xs) / 1.25, x1 = Math.max(...xs) * 1.25;
  const y1 = Math.max(...ys) * 1.1 || 1;
  const X = (v: number) => M.l + ((Math.log(v) - Math.log(x0)) / (Math.log(x1) - Math.log(x0))) * (W - M.l - M.r);
  const Y = (v: number) => H - M.b - (v / y1) * (H - M.t - M.b);

  const svg = s('svg', { viewBox: `0 0 ${W} ${H}`, class: 'chart-svg', role: 'img', 'aria-label': `${metric.axis} against size for ${pts.length} modes in ${sec.label}. The table lists the same values.` });
  const axes = s('g', { class: 'axes' });
  for (const t of logTicks(x0, x1)) {
    axes.append(s('line', { x1: X(t), x2: X(t), y1: M.t, y2: H - M.b, class: 'gridline' }), s('text', { x: X(t), y: H - M.b + 14, class: 'tick', 'text-anchor': 'middle' }, f.bytes(t)));
  }
  for (const t of linTicks(y1)) {
    axes.append(s('line', { x1: M.l, x2: W - M.r, y1: Y(t), y2: Y(t), class: 'gridline' }), s('text', { x: M.l - 6, y: Y(t) + 3.5, class: 'tick', 'text-anchor': 'end' }, metric.fmt(t)));
  }
  axes.append(
    s('text', { x: (M.l + W - M.r) / 2, y: H - 6, class: 'axis-label', 'text-anchor': 'middle' }, 'Measured size in this scene (log)'),
    s('text', { x: 12, y: (M.t + H - M.b) / 2, class: 'axis-label', 'text-anchor': 'middle', transform: `rotate(-90 12 ${(M.t + H - M.b) / 2})` }, metric.axis),
  );
  svg.append(axes);

  for (const codec of new Set(pts.map((p) => p.m.codec))) {
    const line = pts.filter((p) => p.m.codec === codec && p.m.group === 'core').sort((a, c) => a.m.quality - c.m.quality);
    if (line.length > 1) svg.append(s('polyline', { class: `series series-${codec}`, points: line.map((p) => `${X(p.x)},${Y(p.y)}`).join(' ') }));
    const last = line[line.length - 1];
    if (last) svg.append(s('text', { class: 'series-label', x: X(last.x) + 8, y: Y(last.y) - 8 }, f.codecName(codec)));
  }

  const layer = s('g', { class: 'points' });
  for (const p of pts) {
    const cx = X(p.x), cy = Y(p.y);
    const g = s('g', { class: 'pt-g', 'data-mode': p.m.id });
    g.append(s('circle', { class: 'hit', cx, cy, r: 11 }), shape(p.m, cx, cy));
    if (p.m.group === 'core') g.append(s('text', { class: 'q', x: cx, y: p.m.codec === 'webp' ? cy - 9 : cy + 15, 'text-anchor': 'middle' }, `q${p.m.quality}`));
    g.append(
      s('title', {}, `${f.modeTitle(p.m)} · ${f.metres(p.m.resolutionM)} · ${p.m.tileSize} px${p.m.group !== 'core' ? ` · probe ${f.encoderNote(p.m)}` : ''}\n${f.bytes(p.x)} · ${metric.label} ${metric.fmt(p.y)}`),
    );
    g.addEventListener('click', () => o.pick(p.m.id));
    layer.append(g);
  }
  svg.append(layer);

  for (const side of ['a', 'b'] as const) {
    const p = pts.find((q) => q.m.id === o.selected[side]);
    if (!p) continue;
    const cx = X(p.x), cy = Y(p.y);
    svg.append(s('g', { class: `sel sel-${side}` },
      s('circle', { cx, cy, r: 9.5 }),
      s('rect', { x: cx - 8, y: cy - 30, width: 16, height: 16, rx: 2 }),
      s('text', { x: cx, y: cy - 18, 'text-anchor': 'middle' }, side.toUpperCase())));
  }

  wrap.append(svg, h('figcaption', { class: 'legend' },
    h('span', { class: 'lg lg-avif' }, 'AVIF'), h('span', { class: 'lg lg-webp' }, 'WebP'), h('span', { class: 'lg lg-probe' }, 'Encoder probe'),
    skipped ? h('span', { class: 'lg-note' }, `${skipped} without a measured value`) : null),
    h('p', { class: 'note' }, metric.note, ' Quality numbers are each codec\'s own scale.'));
  return wrap;
}
