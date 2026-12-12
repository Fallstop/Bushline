import { distance, fold, type LngLat } from './geo.ts';
import type { Place, SearchHit } from './types';

type Candidate = { p: Entry; rank: number; d: number; alias?: string };
export interface Entry extends Place {
  folded: string;
  aliases?: { label: string; key: string }[];
}
export interface Feature {
  id: string;
  geometry: { coordinates: LngLat };
  properties: Omit<Place, 'id' | 'at'> & { alt?: { name: string }[] };
}

export function entry(f: Feature): Entry {
  const { name, type, district, official, alt } = f.properties;
  const p: Entry = { id: f.id, at: f.geometry.coordinates, name, type, district, official, folded: fold(name) };
  if (alt?.length) p.aliases = alt.map(({ name }) => ({ label: name, key: fold(name) }));
  return p;
}

export function rank(key: string, term: string) {
  const at = key.indexOf(term);
  if (at < 0) return Infinity;
  if (!at) return key.length === term.length ? 0 : 2;
  return key[at-1] === ' ' ? 4 : 6;
}

/** Use the same order as Android. Allocate only the final few winners, never an intermediate
 * object for every name or a full sort of every match. Aliases share their feature's slot. */
export function findPlaces(entries: Entry[], term: string, from: LngLat, limit = 12): SearchHit[] {
  if (!term || limit < 1) return [];
  const best: Candidate[] = [];
  for (const p of entries) {
    let score = rank(p.folded, term), alias: string | undefined;
    if (p.aliases && score > 0) for (const a of p.aliases) {
      const r = rank(a.key,term) + 1;
      if (r < score) { score = r; alias = a.label; }
    }
    if (score === Infinity || (score && best.length === limit && score > best[limit-1].rank)) continue;
    const d = distance(from,p.at);
    if (!score && (d < 20000 || p.type === 'City' || p.type === 'Town')) score = -1;
    let i = best.length;
    while (i > 0 && (best[i-1].rank > score || (best[i-1].rank === score && best[i-1].d > d))) i--;
    if (i >= limit) continue;
    best.splice(i,0,{ p, rank: score, d, alias });
    if (best.length > limit) best.pop();
  }
  return best.map(({ p, alias }) => ({
    kind: 'place', id: p.id, name: p.name, detail: [alias, p.type, p.district].filter(Boolean).join(' · '), at: p.at,
  }));
}

interface Named {
  folded: string;
  at: LngLat;
}

/** Rank all DOC sources together before constructing detailed rows. Keep the
 * published order for ties, even when two walks have the same starting point. */
export function closestNames<T extends Named>(groups: Iterable<T>[], term: string, from: LngLat,
  accept?: (item: T) => boolean, limit = 30): T[] {
  if (!term || limit < 1) return [];
  const result: { item: T; score: number; metres: number }[] = [];
  for (const group of groups) for (const item of group) {
    const score = rank(item.folded,term);
    if (!Number.isFinite(score) || (result.length === limit && score > result[limit-1].score) || (accept && !accept(item))) continue;
    const metres = distance(from,item.at);
    let i = result.length;
    while (i && (result[i-1].score > score || (result[i-1].score === score && result[i-1].metres > metres))) i--;
    if (i >= limit) continue;
    result.splice(i,0,{ item, score, metres });
    if (result.length > limit) result.pop();
  }
  return result.map(r => r.item);
}
