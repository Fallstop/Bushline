import type { Mode, Range, SideSource } from './types';

const NA = '—';

export function bytes(n: number | null | undefined): string {
  if (n === null || n === undefined) return NA;
  const units = ['B', 'kB', 'MB', 'GB', 'TB'];
  let v = n, i = 0;
  while (Math.abs(v) >= 1000 && i < units.length - 1) { v /= 1000; i++; }
  const digits = i === 0 ? 0 : v >= 100 ? 0 : v >= 10 ? 1 : 2;
  return `${v.toFixed(digits)} ${units[i]}`;
}

export function seconds(s: number | null | undefined): string {
  if (s === null || s === undefined) return NA;
  if (s < 1) return `${(s * 1000).toFixed(s < 0.01 ? 2 : 0)} ms`;
  if (s < 120) return `${s.toFixed(s < 10 ? 2 : 1)} s`;
  if (s < 7200) return `${(s / 60).toFixed(1)} min`;
  if (s < 172800) return `${(s / 3600).toFixed(1)} h`;
  return `${(s / 86400).toFixed(1)} d`;
}

export function count(n: number | null | undefined): string {
  return n === null || n === undefined ? NA : n.toLocaleString('en-NZ');
}

export function fixed(n: number | null | undefined, digits = 2): string {
  return n === null || n === undefined ? NA : n.toFixed(digits);
}

/** Estimates: central value with the observed scene range, always marked with ~. */
export function est(r: Range | null | undefined, f: (n: number) => string): string {
  return r ? `~${f(r.central)}` : NA;
}

export function estRange(r: Range | null | undefined, f: (n: number) => string): string {
  return r ? `${f(r.min)} – ${f(r.max)}` : NA;
}

export const metres = (m: number): string => `${m % 1 === 0 ? m.toFixed(0) : m.toString()} m`;

export function codecName(codec: string): string {
  return codec === 'avif' ? 'AVIF' : codec === 'webp' ? 'WebP' : codec.toUpperCase();
}

/** Encoder settings that distinguish probes from the core ladder. */
export function encoderNote(m: Mode): string {
  const e = m.encoder;
  const parts: string[] = [];
  if (typeof e.speed === 'number') parts.push(`speed ${e.speed}`);
  if (typeof e.subsampling === 'string') parts.push(e.subsampling);
  if (typeof e.method === 'number') parts.push(`method ${e.method}`);
  return parts.join(' · ');
}

export function variantKey(m: Mode): string {
  return `${m.group}|${encoderNote(m)}`;
}

export function modeTitle(m: Mode): string {
  return `${codecName(m.codec)} q${m.quality}`;
}

export function sourceTitle(s: SideSource): string {
  return s.kind === 'reference' ? 'Original PNG' : modeTitle(s.mode);
}
