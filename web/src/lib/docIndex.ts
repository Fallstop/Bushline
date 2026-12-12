import { fold, type LngLat } from './geo.ts';
import { expandLines, storeLines, type LineBuffer } from './lineBuffer.ts';
import { boundsOf, type Bounds } from './walkGeometry.ts';
import type { DocFeature, DocKind } from './types';

/** A search entry and one exact, flat copy of the original line, shared with the tile index. */
export interface Listed {
  id: string;
  at: LngLat;
  folded: string;
  bounds: Bounds;
  properties: DocFeature['properties'];
  geometryType: DocFeature['geometry']['type'];
  line?: LineBuffer;
}

function midpoint(pieces: LngLat[][]): LngLat {
  let mid = Math.floor(pieces.reduce((n,l) => n+l.length,0)/2);
  for (const line of pieces) {
    if (mid < line.length) return line[mid];
    mid -= line.length;
  }
  throw Error('Empty DOC line');
}

export function listed(f: DocFeature, kind: DocKind): Listed {
  const g = f.geometry, p = f.properties;
  if ((g.type === 'Point') === (kind === 'tracks')) throw Error('Unexpected DOC geometry');
  const parts = g.type === 'Point' ? [[g.coordinates]] : g.type === 'LineString' ? [g.coordinates] : g.coordinates;
  // Keep the normalised characteristics, the track accuracy and the hut type.
  // The other raw ArcGIS fields duplicate those values or are never displayed.
  const properties = {
    assetId:p.assetId, name:p.name ?? '', kind, characteristics:p.characteristics,
    quality: kind === 'tracks' ? {DataCaptureAccuracyStr:p.quality?.DataCaptureAccuracyStr} : undefined,
    rawProperties: kind === 'huts' ? {SubObjectType:p.rawProperties?.SubObjectType} : undefined,
  };
  return {
    id:f.id, at:midpoint(parts), bounds:boundsOf(parts), folded:fold(properties.name), properties,
    geometryType: g.type, line:g.type === 'Point' ? undefined : storeLines(parts),
  };
}

/** Materialise a GeoJSON feature only when its detail page is requested. */
export function featureOf(f: Listed, lines: LngLat[][]): DocFeature {
  const type = f.geometryType;
  const geometry = type === 'Point' ? {type,coordinates:f.at} as const
    : type === 'LineString' ? {type,coordinates:lines[0]} as const : {type,coordinates:lines} as const;
  return { type:'Feature', id:f.id, geometry, properties:f.properties };
}

export function linesOf(f: Listed) {
  return f.line ? expandLines(f.line) : [[f.at]];
}
