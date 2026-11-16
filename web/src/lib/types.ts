import type { LngLat } from './geo';

export type DocKind = 'tracks' | 'huts' | 'campsites';

/** A DOC feature as the dataset stores it (docs/doc-national.md). */
export interface DocFeature {
  type: 'Feature';
  id: string;
  geometry: { type: 'Point'; coordinates: LngLat } | { type: 'LineString'; coordinates: LngLat[] } | { type: 'MultiLineString'; coordinates: LngLat[][] };
  properties: {
    assetId: string;
    name: string;
    kind: DocKind;
    characteristics: { [key: string]: (string | null)[] };
    quality?: { [key: string]: unknown };
    rawProperties?: { [key: string]: unknown };
    clipped?: boolean;
  };
}

export interface Place {
  id: string;
  name: string;
  type: string;
  district?: string;
  official: boolean;
  at: LngLat;
}

export interface SearchHit {
  kind: 'track' | 'hut' | 'campsite' | 'place';
  id: string;
  name: string;
  detail: string;
  at: LngLat;
  bounds?: [number, number, number, number];
}

export interface DocDetail {
  feature: DocFeature;
  bounds: [number, number, number, number];
  lengthMetres?: number;
  nearby: SearchHit[];
}

export interface DatasetInfo {
  id: string;
  name: string;
  snapshotDate: string;
  attribution: string;
}
