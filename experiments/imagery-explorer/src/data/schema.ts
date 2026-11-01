import type { Benchmark, Hotspot, Mode, Result, Section, Source } from './types';
import { resultKey } from './types';
import { normalizeEstimates } from './estimates';

/** Thrown for any shape problem; the message is shown to the user verbatim. */
export class DataError extends Error {}

type Obj = Record<string, unknown>;

const isObj = (v: unknown): v is Obj => typeof v === 'object' && v !== null && !Array.isArray(v);
const isNum = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v);

function str(o: Obj, key: string, where: string): string {
  const v = o[key];
  if (typeof v !== 'string' || v === '') throw new DataError(`${where}: \`${key}\` must be a non-empty string.`);
  return v;
}

function num(o: Obj, key: string, where: string, positive = true): number {
  const v = o[key];
  if (!isNum(v) || (positive && v <= 0)) throw new DataError(`${where}: \`${key}\` must be a ${positive ? 'positive ' : ''}number.`);
  return v;
}

function arr(o: Obj, key: string, where: string): unknown[] {
  const v = o[key];
  if (!Array.isArray(v)) throw new DataError(`${where}: \`${key}\` must be an array.`);
  return v;
}

/** Templates are resolved against benchmark.json; anything leaving that directory is rejected. */
function safeTemplate(t: string, where: string): string {
  if (/^[a-z][a-z0-9+.-]*:/i.test(t) || t.startsWith('/') || t.split('/').includes('..')) {
    throw new DataError(`${where}: tile URL template must be a relative path inside the bundle.`);
  }
  return t;
}

const SAFE_ID = /^[A-Za-z0-9._-]+$/;

function id(o: Obj, key: string, where: string): string {
  const v = str(o, key, where);
  if (!SAFE_ID.test(v)) throw new DataError(`${where}: \`${key}\` "${v}" may only use letters, digits, ".", "_" and "-".`);
  return v;
}

function hotspot(v: unknown, where: string): Hotspot {
  if (!isObj(v)) throw new DataError(`${where} must be an object.`);
  const x = num(v, 'x', where, false), y = num(v, 'y', where, false);
  if (x < 0 || x > 1 || y < 0 || y > 1) throw new DataError(`${where}: x and y are normalized and must be within 0–1.`);
  return { id: str(v, 'id', where), label: str(v, 'label', where), x, y };
}

function section(v: unknown, i: number): Section {
  const where = `sections[${i}]`;
  if (!isObj(v)) throw new DataError(`${where} must be an object.`);
  const ref = v.reference;
  if (!isObj(ref)) throw new DataError(`${where}: \`reference\` must be an object.`);
  const b = v.boundsNztm;
  const bounds = Array.isArray(b) && b.length === 4 && b.every(isNum) ? (b as Section['boundsNztm']) : null;
  const hs = Array.isArray(v.hotspots) ? v.hotspots : [];
  return {
    id: id(v, 'id', where),
    label: str(v, 'label', where),
    description: typeof v.description === 'string' ? v.description : '',
    boundsNztm: bounds,
    widthM: num(v, 'widthM', where),
    heightM: num(v, 'heightM', where),
    nativeResolutionM: num(v, 'nativeResolutionM', where),
    nativeWidth: num(v, 'nativeWidth', where),
    nativeHeight: num(v, 'nativeHeight', where),
    reference: {
      tileSize: num(ref, 'tileSize', `${where}.reference`),
      columns: num(ref, 'columns', `${where}.reference`),
      rows: num(ref, 'rows', `${where}.reference`),
      urlTemplate: safeTemplate(str(ref, 'urlTemplate', `${where}.reference`), `${where}.reference`),
    },
    hotspots: hs.map((h, j) => hotspot(h, `${where}.hotspots[${j}]`)),
  };
}

function mode(v: unknown, i: number): Mode {
  const where = `modes[${i}]`;
  if (!isObj(v)) throw new DataError(`${where} must be an object.`);
  return {
    id: id(v, 'id', where),
    codec: str(v, 'codec', where).toLowerCase(),
    quality: num(v, 'quality', where, false),
    resolutionM: num(v, 'resolutionM', where),
    tileSize: num(v, 'tileSize', where),
    extension: id(v, 'extension', where),
    encoder: isObj(v.encoder) ? v.encoder : {},
    group: typeof v.group === 'string' ? v.group : 'core',
  };
}

const nullableNum = (v: unknown): number | null => (isNum(v) ? v : null);
const RESULT_KEYS = ['bytes', 'tileCount', 'containerOverheadBytes', 'encodeSumS', 'decodeSumS', 'wallS', 'validPixels', 'rgbRmse'] as const;

function omitted(v: unknown): Set<string> {
  const out = new Set<string>();
  if (!Array.isArray(v)) return out;
  for (const t of v) {
    if (typeof t === 'string' && /^\d+-\d+$/.test(t)) out.add(t);
    else if (Array.isArray(t) && t.length === 2 && t.every(isNum)) out.add(`${t[0]}-${t[1]}`);
    else if (isObj(t) && isNum(t.x) && isNum(t.y)) out.add(`${t.x}-${t.y}`);
  }
  return out;
}

function result(v: unknown, i: number): Result {
  const where = `results[${i}]`;
  if (!isObj(v)) throw new DataError(`${where} must be an object.`);
  const r: Result = {
    sectionId: str(v, 'sectionId', where),
    modeId: str(v, 'modeId', where),
    bytes: null, tileCount: null, containerOverheadBytes: null, encodeSumS: null,
    decodeSumS: null, wallS: null, validPixels: null, rgbRmse: null,
    omittedTiles: omitted(v.omittedTiles),
    extra: {},
  };
  for (const k of RESULT_KEYS) r[k] = nullableNum(v[k]);
  for (const [k, val] of Object.entries(v)) {
    if (!(RESULT_KEYS as readonly string[]).includes(k) && isNum(val)) r.extra[k] = val;
  }
  return r;
}

export function parseBenchmark(raw: unknown, baseUrl: URL): Benchmark {
  if (!isObj(raw)) throw new DataError('benchmark.json must contain a JSON object.');
  if (raw.schemaVersion !== 1) {
    throw new DataError(`benchmark.json has schemaVersion ${JSON.stringify(raw.schemaVersion)}; this viewer reads schemaVersion 1 only.`);
  }
  const warnings: string[] = [];
  const sections = arr(raw, 'sections', 'benchmark.json').map(section);
  const modes = arr(raw, 'modes', 'benchmark.json').map(mode);
  if (!sections.length) throw new DataError('benchmark.json lists no sections.');
  if (!modes.length) throw new DataError('benchmark.json lists no modes.');
  const sectionIds = new Set(sections.map((s) => s.id));
  const modeIds = new Set(modes.map((m) => m.id));
  if (sectionIds.size !== sections.length) throw new DataError('Section ids are not unique.');
  if (modeIds.size !== modes.length) throw new DataError('Mode ids are not unique.');

  const results = new Map<string, Result>();
  arr(raw, 'results', 'benchmark.json').forEach((v, i) => {
    const r = result(v, i);
    if (!sectionIds.has(r.sectionId) || !modeIds.has(r.modeId)) {
      warnings.push(`results[${i}] refers to an unknown section or mode and was ignored.`);
      return;
    }
    results.set(resultKey(r.sectionId, r.modeId), r);
  });
  const missing = sections.length * modes.length - results.size;
  if (missing > 0) warnings.push(`${missing} section/mode combinations have no measured result.`);

  const sources: Source[] = Array.isArray(raw.sources)
    ? raw.sources.filter(isObj).filter((s) => typeof s.title === 'string' && typeof s.url === 'string' && /^https?:\/\//.test(s.url as string))
        .map((s) => ({ title: s.title as string, url: s.url as string }))
    : [];
  const attribution = typeof raw.attribution === 'string' && raw.attribution.trim() ? raw.attribution : '';
  if (!attribution) warnings.push('benchmark.json has no attribution text.');

  const estimates = normalizeEstimates(raw.estimates, modeIds, warnings);
  return {
    schemaVersion: 1,
    generatedAt: typeof raw.generatedAt === 'string' ? raw.generatedAt : '',
    attribution,
    sources,
    meta: isObj(raw.benchmark) ? raw.benchmark : {},
    sections,
    modes,
    results,
    estimates,
    baseUrl,
    warnings,
  };
}
