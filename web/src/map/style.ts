// The map style: the Android app's template (assets/style/alidade.json) wired
// to the current release, ported from AlidadeStyle, LayerSources and ReliefStyle.

import type { StyleSpecification, LayerSpecification, SourceSpecification } from 'maplibre-gl';
import template from '../../../androidApp/src/main/assets/style/alidade.json';
import type { LayerJson } from '../lib/api';
import { DOC_KINDS, docUrl } from './docScheme';
import type { Basemap, Overlays } from '../state/store';

const SOURCE_FOR_LAYER: { [layer: string]: string } = { osm: 'vector', topo50: 'topo', aerial: 'imagery', satellite: 'satellite', elevation: 'dem' };
export const TOPO_VECTOR_LAYER = 'topo-vector';

/** The style's OSM paint is written for one schema; another would draw wrongly. */
const drawable = (l: LayerJson) => l.bushline.kind !== 'vector' || (l.bushline.schema?.name === 'protomaps-basemap' && l.bushline.schema?.version === '4.15.2');

export interface Wired {
  style: StyleSpecification;
  /** Zoom from which each raster basemap draws everywhere it has tiles. */
  rasterFrom: { topo?: number; aerial?: number };
  /** The layer the vector Topo custom layer is inserted before. */
  topoBefore?: string;
}

// Trip overlays have their own sources in tripLayers.ts.
const NOT_ON_WEB = new Set(['available', 'section']);

export function buildStyle(layers: Map<string, LayerJson>): Wired {
  const t = structuredClone(template) as unknown as StyleSpecification;
  const sources: { [id: string]: SourceSpecification } = Object.fromEntries(Object.entries(t.sources).filter(([id]) => !NOT_ON_WEB.has(id)));
  let dem: LayerJson | undefined;
  for (const [id, l] of layers) {
    const sid = SOURCE_FOR_LAYER[id];
    if (!sid || !drawable(l)) continue;
    const isDem = !!l.bushline.dem;
    if (sid === 'dem') {
      if (!isDem || l.bushline.dem?.encoding !== 'mapbox') continue;
      dem = l;
    }
    sources[sid] = {
      type: isDem ? 'raster-dem' : l.bushline.kind,
      ...(isDem ? { encoding: 'mapbox' } : {}),
      // DEM tiles go through demfill://, which repairs their no-data pixels.
      tiles: l.tiles.map((u) => (isDem ? `demfill://${u}` : location.origin + u)),
      minzoom: l.minzoom,
      maxzoom: l.maxzoom,
      tileSize: l.bushline.tileSize,
      bounds: l.bounds,
      attribution: l.attribution,
    } as SourceSpecification;
  }
  // Aerial capped one zoom lower: where a z18 tile is transparent, the z17 beneath shows instead of satellite.
  const aerial = sources.imagery as { maxzoom: number; minzoom: number; tileSize: number } | undefined;
  let fallbackMin: number | undefined;
  if (aerial && aerial.maxzoom > aerial.minzoom) {
    const { attribution: _a, ...rest } = aerial as unknown as { attribution?: string };
    sources['imagery-fallback'] = { ...(rest as object), maxzoom: aerial.maxzoom - 1 } as SourceSpecification;
    fallbackMin = Math.max(0, aerial.maxzoom - 0.5 - Math.log2(512 / aerial.tileSize));
  }
  let out = (t.layers as LayerSpecification[])
    .filter((l) => !('source' in l) || (l.source as string) in sources)
    .map((l) => (l.id === 'imagery-fallback-raster' && fallbackMin != null ? { ...l, minzoom: fallbackMin } : l));
  if (dem) out = splitRelief(sources, out, dem);
  out = withWalkLine(sources, out);
  // Only DOC's three national overlays are tiled. A selected guide walk is local GeoJSON.
  for (const kind of DOC_KINDS) {
    const source = 'doc-' + kind;
    sources[source] = { type: 'vector', tiles:[docUrl(kind)], minzoom:8, maxzoom:14 };
    for (const layer of out) if ('source' in layer && layer.source === source) {
      Object.assign(layer, { 'source-layer': source });
    }
  }
  // The vector Topo layer goes over the scanned sheets and their relief, under everything else.
  const lastRelief = out.reduce((at, l, i) => (l.id.startsWith('relief-raster') || l.id === 'topo-raster' ? i : at), -1);
  const topoBefore = out[lastRelief + 1]?.id;
  const from = (id: string) => {
    const s = sources[id] as { minzoom?: number; tileSize?: number } | undefined;
    return s?.minzoom == null ? undefined : s.minzoom - 0.5 - Math.log2(512 / (s.tileSize ?? 512));
  };
  return {
    style: { ...t, glyphs: `${location.origin}/glyphs/{fontstack}/{range}.pbf`, sources, layers: out },
    rasterFrom: { topo: from('topo'), aerial: from('satellite') ?? from('imagery') },
    topoBefore,
  };
}

/** The id of the source a walk page puts DOC's line for the walk in. */
export const WALK_SOURCE = 'walk-selected';

/**
 * A DOC walk's line, drawn like a selected DOC track (the guide's walks are not in the DOC
 * dataset's track source). Always shown, at every zoom: a walk page frames the whole line.
 */
function withWalkLine(sources: { [id: string]: SourceSpecification }, layers: LayerSpecification[]) {
  sources[WALK_SOURCE] = { type: 'geojson', data: { type: 'FeatureCollection', features: [] } };
  return layers.flatMap((l) => {
    if (l.id !== 'doc-track-selected-casing' && l.id !== 'doc-track-selected') return [l];
    const { filter: _f, minzoom: _m, ...rest } = l as LayerSpecification & { filter?: unknown; minzoom?: number };
    return [l, { ...rest, id: l.id.replace('doc-track', 'walk'), source: WALK_SOURCE } as LayerSpecification];
  });
}

/** Elevation cells from cellZoom, the overview archive below it (ReliefStyle.split). */
function splitRelief(sources: { [id: string]: SourceSpecification }, layers: LayerSpecification[], dem: LayerJson) {
  const cells = sources.dem as object;
  const overview = dem.bushline.overview && dem.bushline.cellZoom > dem.minzoom ? dem.bushline.overview : undefined;
  sources.dem = { ...cells, minzoom: dem.bushline.cellZoom } as SourceSpecification;
  if (overview) {
    const { attribution: _a, ...rest } = cells as { attribution?: string };
    sources['dem-overview'] = { ...rest, minzoom: dem.minzoom, maxzoom: Math.min(overview.maxzoom, dem.bushline.cellZoom - 1) } as SourceSpecification;
  }
  return layers.flatMap((l) => {
    if (!('source' in l) || l.source !== 'dem') return [l];
    const near = { ...l, minzoom: dem.bushline.cellZoom } as LayerSpecification;
    if (!overview) return [near];
    return [{ ...l, id: `${l.id}-overview`, source: 'dem-overview', maxzoom: dem.bushline.cellZoom } as LayerSpecification, near];
  });
}

/** Vector detail an opaque raster basemap covers completely once it draws. */
const UNDER_RASTER = new Set(['vec-wood', 'vec-scrub', 'vec-rock', 'vec-sand', 'vec-wetland', 'vec-settled', 'vec-stream', 'vec-reserve-edge', 'vec-building', 'vec-ferry', 'vec-road-casing', 'vec-road', 'vec-road-major', 'vec-path']);

/**
 * Which layers draw for a basemap and overlays (AlidadeStyle.isVisible); `under` is true once the
 * raster covers. Vector Topo has no raster beneath it: while it draws, MapLibre shows only the
 * overlays above it, and where it cannot (`vectorDraws` false: zoomed out past its coarsest level,
 * or failed) the map is the OSM basemap, which the UI says.
 */
export function isVisible(id: string, basemap: Basemap, o: Overlays, under: boolean, vectorDraws = true, gaps = false): boolean {
  if (id === TOPO_VECTOR_LAYER) return basemap === 'topo';
  if (basemap === 'topo') {
    if (!vectorDraws) return isVisible(id, 'osm', o, false);
    // OSM labels sit above Topo. Keep them off intact tiles when filling a gap.
    if (gaps && id.startsWith('vec-') && !id.endsWith('-label')) return true;
    if (id === 'background') return true;
    if (/^(topo-|vec-|relief-|imagery-)/.test(id)) return false;
    // Like the scanned sheet, Topo already carries LINZ hut names. Show
    // the DOC name when the backing map has to fill holes in the sheet.
    return isVisible(id, 'scan', o, !gaps);
  }
  const topo = basemap === 'scan';
  if (UNDER_RASTER.has(id)) return basemap === 'osm' || !under;
  if (id.startsWith('topo-')) return topo;
  if (id.startsWith('imagery-')) return basemap === 'aerial';
  if (id.startsWith('vec-') && id.endsWith('-label')) return !topo;
  if (id.startsWith('relief-vector')) return o.hillshade && basemap === 'osm';
  if (id.startsWith('relief-raster')) return o.hillshade && topo;
  if (id === 'doc-track-halo') return o.tracks && basemap === 'aerial';
  if (id.startsWith('doc-track')) return o.tracks;
  if (id === 'doc-hut-label') return o.huts && (!topo || !under);
  if (id.startsWith('doc-hut')) return o.huts;
  if (id.startsWith('doc-campsite')) return o.campsites;
  return true;
}

/** How far each basemap zooms before it only magnifies. Vector Topo stays sharp. */
export const MAX_ZOOM: { [b in Basemap]: number } = { topo: 17.5, scan: 15, osm: 16.5, aerial: 17.5 };
