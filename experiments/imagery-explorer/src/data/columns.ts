import type { Benchmark, Mode, Range } from './types';
import { resultFor } from './model';
import * as f from './format';

export type Kind = 'mode' | 'measured' | 'estimate';

export interface Column {
  key: string;
  label: string;
  /** Unit or scope shown under the label. */
  sub: string;
  kind: Kind;
  title: string;
  value(b: Benchmark, sectionId: string, m: Mode): number | null;
  text(b: Benchmark, sectionId: string, m: Mode): string;
  range?(b: Benchmark, m: Mode): Range | null;
}

const res = (b: Benchmark, s: string, m: Mode) => resultFor(b, s, m.id);
const extra = (b: Benchmark, s: string, m: Mode, k: string): number | null => {
  const v = res(b, s, m)?.extra[k];
  return typeof v === 'number' ? v : null;
};

function measured(key: string, label: string, sub: string, title: string, get: (b: Benchmark, s: string, m: Mode) => number | null, fmt: (n: number | null) => string): Column {
  return { key, label, sub, kind: 'measured', title, value: get, text: (b, s, m) => fmt(get(b, s, m)) };
}

function estimate(key: string, label: string, sub: string, title: string, get: (b: Benchmark, m: Mode) => Range | null, fmt: (n: number) => string): Column {
  return {
    key, label, sub, kind: 'estimate', title,
    value: (b, _s, m) => get(b, m)?.central ?? null,
    text: (b, _s, m) => f.est(get(b, m), fmt),
    range: get,
  };
}

export const COLUMNS: Column[] = [
  {
    key: 'mode', label: 'Mode', sub: 'codec · px · tile', kind: 'mode', title: 'Codec, quality on its own scale, pixel spacing and tile size',
    value: () => null,
    text: (_b, _s, m) => `${f.modeTitle(m)} · ${f.metres(m.resolutionM)} · ${m.tileSize}`,
  },
  measured('bytes', 'Size', 'this scene', 'Measured encoded bytes for this scene, all tiles including transparent ones', (b, s, m) => res(b, s, m)?.bytes ?? null, f.bytes),
  measured('fileBits', 'Bits', 'per valid px', 'File bits per valid (non-transparent) pixel; includes the cost of encoding transparent tiles', (b, s, m) => extra(b, s, m, 'fileBitsPerValidPixel'), (n) => f.fixed(n, 3)),
  measured('rgbRmse', 'RMSE', 'same-res, 0–255', 'RGB error against the same-resolution source on valid pixels. Not perceptual; excludes pixel-spacing loss', (b, s, m) => res(b, s, m)?.rgbRmse ?? null, (n) => f.fixed(n, 2)),
  measured('tileCount', 'Tiles', 'files', 'Measured tile count, including transparent tiles', (b, s, m) => res(b, s, m)?.tileCount ?? null, f.count),
  measured('containerOverheadBytes', 'Container', 'bytes', 'Container overhead, already included in size', (b, s, m) => res(b, s, m)?.containerOverheadBytes ?? null, f.bytes),
  measured('encodeSumS', 'Encode', 'task sum', 'Sum of per-tile encode elapsed times. Not CPU time and not parallel time', (b, s, m) => res(b, s, m)?.encodeSumS ?? null, f.seconds),
  measured('decodeSumS', 'Decode', 'task sum', 'Sum of per-tile decode elapsed times on the benchmark machine (dav1d / libwebp), not this browser', (b, s, m) => res(b, s, m)?.decodeSumS ?? null, f.seconds),
  measured('wallS', 'Batch wall', '4 workers', 'Measured four-worker batch elapsed time, including decode, verification, hashing and checkpoints', (b, s, m) => res(b, s, m)?.wallS ?? null, f.seconds),
  estimate('parkBytes', 'Park size', 'est. base only', 'Whole Abel Tasman park, base layer only. Central value; the observed three-scene range is in the detail view', (b, m) => b.estimates.get(m.id)?.park?.bytes ?? null, f.bytes),
  estimate('parkProc', 'Park time', 'est. 4-worker wall', 'Whole park processing at the measured four-worker batch throughput, base layer only', (b, m) => b.estimates.get(m.id)?.park?.processingSeconds ?? null, f.seconds),
  estimate('nzBytes', 'NZ size', 'est. illustrative', 'Illustrative 268,000 km² same-sample scaling, base layer only. Not a representative national prediction', (b, m) => b.estimates.get(m.id)?.national?.bytes ?? null, f.bytes),
  estimate('nzProc', 'NZ time', 'est. 4-worker wall', 'Illustrative national processing at measured four-worker throughput, base layer only', (b, m) => b.estimates.get(m.id)?.national?.processingSeconds ?? null, f.seconds),
];

export const COLUMN_KEYS = COLUMNS.map((c) => c.key);

export function modeOrder(a: Mode, b: Mode): number {
  return a.codec.localeCompare(b.codec) || a.resolutionM - b.resolutionM || a.tileSize - b.tileSize
    || a.group.localeCompare(b.group) || a.quality - b.quality || a.id.localeCompare(b.id);
}
