import type { Stop } from './lineStops';
import type { LngLat } from './geo';
import type { Alerts, GuidePlace } from './guide';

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
  /** Count for this exact DOC entry in the current guide snapshot. */
  alertCount?: number;
  kind: 'track' | 'hut' | 'campsite' | 'walk' | 'place';
  id: string;
  name: string;
  detail: string;
  at: LngLat;
  bounds?: [number, number, number, number];
}

export type RouteStop = Stop<SearchHit>;

export interface DocDetail {
  feature: DocFeature;
  bounds: [number, number, number, number];
  lengthMetres?: number;
  nearby: SearchHit[];
  stops?: RouteStop[];
  /** What the DOC guide says about a hut or campsite, once the guide has loaded. */
  guide?: GuidePlace;
  alerts?: Alerts;
  /** DOC walks starting on a track. */
  walks?: SearchHit[];
}

export interface DatasetInfo {
  id: string;
  name: string;
  snapshotDate: string;
  attribution: string;
  /** The guide's: when DOC's alerts were last fetched, if the guide says. */
  alertsAt?: string;
  /** The live alerts' own credit line, while live alerts are shown. */
  alertsAttribution?: string;
}
