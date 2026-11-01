import type { Benchmark, Mode, Result, Section, SideSource } from './types';
import { REFERENCE_ID, resultKey } from './types';
import { variantKey } from './format';

/** Everything a side needs to place tiles on the ground. */
export interface Layer {
  key: string;
  format: 'avif' | 'webp' | 'png' | string;
  resolutionM: number;
  tileSize: number;
  columns: number;
  rows: number;
  widthPx: number;
  heightPx: number;
  omitted: Set<string>;
  url: (x: number, y: number) => string;
}

function fill(template: string, vars: Record<string, string | number>): string {
  return template.replace(/\{(\w+)\}/g, (m, k: string) => (k in vars ? String(vars[k]) : m));
}

export function layerFor(b: Benchmark, s: Section, src: SideSource): Layer {
  if (src.kind === 'reference') {
    const r = s.reference;
    return {
      key: `${s.id}/${REFERENCE_ID}`,
      format: 'png',
      resolutionM: s.nativeResolutionM,
      tileSize: r.tileSize,
      columns: r.columns,
      rows: r.rows,
      widthPx: s.nativeWidth,
      heightPx: s.nativeHeight,
      omitted: new Set(),
      url: (x, y) => new URL(fill(r.urlTemplate, { x, y, sectionId: s.id }), b.baseUrl).href,
    };
  }
  const m = src.mode;
  const widthPx = Math.round(s.widthM / m.resolutionM);
  const heightPx = Math.round(s.heightM / m.resolutionM);
  const res = resultFor(b, s.id, m.id);
  return {
    key: `${s.id}/${m.id}`,
    format: m.codec,
    resolutionM: m.resolutionM,
    tileSize: m.tileSize,
    columns: Math.ceil(widthPx / m.tileSize),
    rows: Math.ceil(heightPx / m.tileSize),
    widthPx,
    heightPx,
    omitted: res?.omittedTiles ?? new Set(),
    url: (x, y) => new URL(`assets/encoded/${s.id}/${m.id}/${x}-${y}.${m.extension}`, b.baseUrl).href,
  };
}

export const resultFor = (b: Benchmark, sectionId: string, modeId: string): Result | undefined =>
  b.results.get(resultKey(sectionId, modeId));

export function sourceFor(b: Benchmark, id: string): SideSource | null {
  if (id === REFERENCE_ID) return { kind: 'reference' };
  const m = b.modes.find((x) => x.id === id);
  return m ? { kind: 'mode', mode: m } : null;
}

/** Prefer the shipping experiment's settings (AVIF q35, native, 1024 px) as side A. */
export function defaultModeId(b: Benchmark): string {
  const pref = b.modes.find((m) => m.codec === 'avif' && m.quality === 35 && m.tileSize === 1024 && m.group === 'core' && m.resolutionM === Math.min(...b.modes.map((x) => x.resolutionM)));
  return (pref ?? b.modes[0]).id;
}

export const uniq = <T>(xs: T[]): T[] => [...new Set(xs)];
export const sortedNums = (xs: number[]): number[] => uniq(xs).sort((a, b) => a - b);

export interface Axes { codec: string; quality: number; resolutionM: number; tileSize: number; variant: string }

export const axesOf = (m: Mode): Axes => ({ codec: m.codec, quality: m.quality, resolutionM: m.resolutionM, tileSize: m.tileSize, variant: variantKey(m) });

/**
 * Pick the mode matching the changed axis exactly, keeping the other axes
 * where possible. Earlier keys in `order` are kept in preference to later ones.
 */
export function nearestMode(modes: Mode[], want: Axes, fixed: keyof Axes): Mode | null {
  const order: Array<keyof Axes> = ['codec', 'variant', 'resolutionM', 'tileSize', 'quality'];
  const pool = modes.filter((m) => axesOf(m)[fixed] === want[fixed]);
  if (!pool.length) return null;
  const weight = (k: keyof Axes) => 2 ** (order.length - order.indexOf(k));
  let best: Mode | null = null, bestScore = Infinity;
  for (const m of pool) {
    const a = axesOf(m);
    let score = 0;
    for (const k of order) {
      if (k === fixed || a[k] === want[k]) continue;
      const w = weight(k);
      score += typeof a[k] === 'number' ? w * (1 + Math.abs(Math.log2((a[k] as number) / (want[k] as number)))) : w * 4;
    }
    if (score < bestScore) { best = m; bestScore = score; }
  }
  return best;
}
