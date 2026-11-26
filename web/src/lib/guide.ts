// The DOC guide dataset (docs/doc-guide.md "Schema"): DOC's own words, photos and alerts.

import type { LngLat } from './geo';
import type { SearchHit } from './types';

/** DOC's rich text as `[kind, text]`: a small heading, a paragraph or a bullet. */
export type Block = ['h' | 'p' | 'li', string];

export interface GuideSection {
  title: string;
  blocks: Block[];
  /** Fees, bookings or prices: point people to DOC before they act on it. */
  volatile?: boolean;
}

export interface PhotoVariant { name: 'thumb' | 'full'; w: number; h: number; bytes: number; url: string }

export interface GuidePhoto {
  title?: string;
  alt?: string;
  credit?: string;
  creditUrl?: string;
  licence?: string;
  licenceUrl?: string;
  /** One short line, e.g. "Jo Bloggs / DOC · CC BY 4.0". */
  attribution: string;
  source?: string;
  variants: PhotoVariant[];
}

export interface GuideAlert { date?: string; heading: string; blocks: Block[] }

interface GuideText {
  name: string;
  intro?: string;
  body?: Block[];
  url?: string;
  details?: { label: string; lines: string[] }[];
  sections?: GuideSection[];
  photos?: GuidePhoto[];
}

export interface GuidePlace extends GuideText {
  kind: 'hut' | 'campsite';
  status?: string;
  category?: string;
  bookable?: boolean;
  bunks?: number;
  roadEnd?: string;
  facilities?: string[];
  dogs?: string;
}

export interface GuideWalk extends GuideText {
  kind: 'walk';
  difficulty?: string;
  time?: string;
}

export interface WalkDetail {
  id: string;
  walk: GuideWalk;
  /** The walk's point in DOC's layer: often its start, not always (the Tongariro Alpine Crossing's is at Soda Springs). */
  at: LngLat;
  /** DOC tracks near that point. */
  tracks: SearchHit[];
  /** Huts and campsites near it. */
  nearby: SearchHit[];
}

export const detailLines = (g: GuideText, label: string) => g.details?.find((d) => d.label === label)?.lines;

export const variant = (p: GuidePhoto, name: PhotoVariant['name']) => p.variants.find((v) => v.name === name) ?? p.variants[0];

/** "Advanced, Expert" as DOC lists it; ArcGIS leaves "[]" where it has none. */
export const difficulty = (w: GuideWalk) => (w.difficulty && w.difficulty !== '[]' ? w.difficulty : undefined);
