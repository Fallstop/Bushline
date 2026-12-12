// The DOC guide dataset (docs/doc-guide.md "Schema"): DOC's own words, photos and alerts.

import type { LngLat } from './geo';
import type { RouteStop, SearchHit } from './types';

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

export interface GuideAlert {
  date?: string;
  heading: string;
  blocks: Block[];
  /** Links in DOC's alert (live alerts only; https). */
  links?: { text: string; url: string }[];
}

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
  /** The fields below arrived with the 2026-11-26 guide; older guides lack them. */
  distance?: string;
  dogs?: string;
  /** DOC lists a walk as suitable for wheelchairs and buggies only by setting this. */
  wheelchairs?: boolean | string;
  mtb?: { time?: string; difficulty?: string; durationCategory?: string[] };
  /** Where DOC pins the walk. */
  marker?: LngLat;
}

/** A page's current alerts and when DOC's list was fetched (absent before the 2026-11-26 guide). */
export interface Alerts { alerts: GuideAlert[]; fetchedAt?: string }

export interface WalkReference {
  hit: SearchHit;
  time?: string;
  alerts?: Alerts;
  url?: string;
}

export interface WalkDetail {
  id: string;
  walk: GuideWalk;
  /** DOC's pin for the walk (else its point, else the line's first vertex): often not its start. */
  at: LngLat;
  /** DOC's line for the walk, when the guide has one. */
  lines?: LngLat[][];
  bounds?: [number, number, number, number];
  /** DOC tracks the line runs along, or, for a walk with only a point, near the point. */
  tracks: SearchHit[];
  alerts?: Alerts;
  stops?: RouteStop[];
  /** Places near the walk pin when no stops are mapped along a piece. */
  nearby: SearchHit[];
}

export const detailLines = (g: GuideText, label: string) => g.details?.find((d) => d.label === label)?.lines;

export const variant = (p: GuidePhoto, name: PhotoVariant['name']) => p.variants.find((v) => v.name === name) ?? p.variants[0];

/** "Advanced, Expert" as DOC lists it; ArcGIS leaves "[]" where it has none. */
export const difficulty = (w: GuideWalk) => (w.difficulty && w.difficulty !== '[]' ? w.difficulty : undefined);
