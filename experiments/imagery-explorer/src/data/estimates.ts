import type { Estimate, Quantities, Range, Scenario } from './types';
import { QUANTITY_KEYS } from './types';

/*
 * Reads the additive estimate structure in docs/imagery-explorer-contract.md.
 * A missing or malformed quantity becomes null; nothing is derived here.
 */

type Obj = Record<string, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === 'object' && v !== null && !Array.isArray(v);
const isNum = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v);

function toRange(v: unknown): Range | null {
  if (!isObj(v) || !isNum(v.central) || !isNum(v.min) || !isNum(v.max)) return null;
  return { central: v.central, min: v.min, max: v.max };
}

function quantities(o: unknown): Quantities | null {
  if (!isObj(o)) return null;
  const q = {} as Quantities;
  let any = false;
  for (const k of QUANTITY_KEYS) {
    q[k] = toRange(o[k]);
    if (q[k]) any = true;
  }
  return any ? q : null;
}

function scenario(o: unknown): Scenario | null {
  const q = quantities(o);
  if (!q || !isObj(o)) return null;
  return { ...q, areaKm2: isNum(o.areaKm2) ? o.areaKm2 : null };
}

export function normalizeEstimates(raw: unknown, modeIds: Set<string>, warnings: string[]): Map<string, Estimate> {
  const out = new Map<string, Estimate>();
  if (!Array.isArray(raw)) {
    warnings.push('benchmark.json has no estimates array; scale-up scenarios are not shown.');
    return out;
  }
  let bad = 0;
  for (const e of raw) {
    if (!isObj(e) || typeof e.modeId !== 'string' || !modeIds.has(e.modeId)) { bad++; continue; }
    const park = scenario(e.park), national = scenario(e.national);
    if (!park && !national) { bad++; continue; }
    out.set(e.modeId, {
      modeId: e.modeId,
      baseOnly: typeof e.baseOnly === 'boolean' ? e.baseOnly : null,
      sampledValidAreaKm2: isNum(e.sampledValidAreaKm2) ? e.sampledValidAreaKm2 : null,
      sampledFootprintKm2: isNum(e.sampledFootprintKm2) ? e.sampledFootprintKm2 : null,
      perValidKm2: quantities(e.perValidKm2),
      park,
      national,
    });
  }
  if (bad) warnings.push(bad === 1 ? '1 estimate entry was unreadable and is not shown.' : `${bad} estimate entries were unreadable and are not shown.`);
  const missing = modeIds.size - out.size;
  if (missing > 0 && out.size > 0) warnings.push(missing === 1 ? '1 mode has no scale-up estimate.' : `${missing} modes have no scale-up estimate.`);
  return out;
}
