export interface Source { title: string; url: string }

export interface Hotspot { id: string; label: string; x: number; y: number }

export interface Reference {
  tileSize: number;
  columns: number;
  rows: number;
  urlTemplate: string;
}

export interface Section {
  id: string;
  label: string;
  description: string;
  boundsNztm: [number, number, number, number] | null;
  widthM: number;
  heightM: number;
  nativeResolutionM: number;
  nativeWidth: number;
  nativeHeight: number;
  reference: Reference;
  hotspots: Hotspot[];
}

export type Codec = 'avif' | 'webp' | string;

export interface Mode {
  id: string;
  codec: Codec;
  quality: number;
  resolutionM: number;
  tileSize: number;
  extension: string;
  encoder: Record<string, unknown>;
  group: string;
}

/** Null always means "not measured", never zero. */
export interface Result {
  sectionId: string;
  modeId: string;
  bytes: number | null;
  tileCount: number | null;
  containerOverheadBytes: number | null;
  encodeSumS: number | null;
  decodeSumS: number | null;
  wallS: number | null;
  validPixels: number | null;
  rgbRmse: number | null;
  omittedTiles: Set<string>;
  extra: Record<string, unknown>;
}

export interface Range { central: number; min: number; max: number }

export const QUANTITY_KEYS = ['bytes', 'containerOverheadBytes', 'mediaPayloadBytes', 'processingSeconds', 'encodeTaskSeconds', 'decodeTaskSeconds', 'tileCount'] as const;
export type QuantityKey = (typeof QUANTITY_KEYS)[number];
export type Quantities = Record<QuantityKey, Range | null>;
export interface Scenario extends Quantities { areaKm2: number | null }

/** Base-layer scale-up scenario for one mode. Ranges are scene variability, not confidence. */
export interface Estimate {
  modeId: string;
  /** true: base layer only; false: includes overviews; null: data does not say. */
  baseOnly: boolean | null;
  sampledValidAreaKm2: number | null;
  sampledFootprintKm2: number | null;
  perValidKm2: Quantities | null;
  park: Scenario | null;
  national: Scenario | null;
}

export interface Benchmark {
  schemaVersion: 1;
  generatedAt: string;
  attribution: string;
  sources: Source[];
  meta: Record<string, unknown>;
  sections: Section[];
  modes: Mode[];
  results: Map<string, Result>;
  estimates: Map<string, Estimate>;
  baseUrl: URL;
  warnings: string[];
}

/** What a side shows: an encoded mode, or the lossless reference. */
export type SideSource = { kind: 'mode'; mode: Mode } | { kind: 'reference' };

export const REFERENCE_ID = 'original';

export function resultKey(sectionId: string, modeId: string): string {
  return `${sectionId}\u0000${modeId}`;
}
