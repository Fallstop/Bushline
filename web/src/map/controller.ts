// The one MapLibre map: built from the release, kept in step with the app
// state (basemap, overlays, selection), and asked by the UI to move.

import * as maplibregl from 'maplibre-gl';
import { type Map as MlMap, type LngLatBoundsLike, type PaddingOptions } from 'maplibre-gl';
import 'maplibre-gl/dist/maplibre-gl.css';
// MapLibre's worker with Bushline's additions, bundled by Vite (MapLibre's own lookup assumes its dist folder layout).
import workerUrl from './maplibre.worker.ts?worker&url';
import * as api from '../lib/api';
import type { LngLat } from '../lib/geo';
import type { DocKind } from '../lib/types';
import { useApp, type Basemap, type Overlays } from '../state/store';
import { docUrl } from './docScheme';
import { startData } from './mapData';
import { CAMERA_KEY, opensOnVector, savedCamera, startCamera, startMpp, useMap, vectorDraws } from './mapState';
import { buildStyle, isVisible, MAX_ZOOM, WALK_SOURCE, type Wired } from './style';
import { addTent, registerDemFill, registerDocJson } from './symbols';
import { bootTopo, OVERVIEW_BELOW, stopTopoWorkers } from './topoBoot';

maplibregl.setWorkerUrl(workerUrl);

export { useMap, vectorDraws };

const MAINLAND: LngLatBoundsLike = [166.4, -47.3, 178.6, -34.4];
const LIMITS: LngLatBoundsLike = [[163, -49], [182, -32]];
const TOPO_LAYER = 'topo-vector';
let map: MlMap | null = null;
let wired: Wired | null = null;
let under = false;
let topoAdding = false;
/** Set once DOC is on the map: vector Topo then starts even before it can draw. */
let topoSoon = false;
/** The style has loaded (`isStyleLoaded` also waits for every tile, including DOC's GeoJSON). */
let styled = false;
/** DOC layers waiting for their sources, as object URLs. */
const pendingDoc = new Map<DocKind, string>();
let watchId: number | null = null;
/** Pixels the sheet covers, so framing keeps things in the visible part. */
let cover = { top: 0, bottom: 0, left: 0, right: 0 };

export const getMap = () => map;

export function setCover(p: Partial<typeof cover>) {
  cover = { ...cover, ...p };
}

const padding = (extra = 48): PaddingOptions => ({
  top: cover.top + extra + 64,
  bottom: cover.bottom + extra,
  left: cover.left + extra,
  right: cover.right + extra,
});

function report() {
  if (!map) return;
  const c = map.getCenter();
  const zoom = map.getZoom();
  const mpp = (40075016.686 * Math.cos((c.lat * Math.PI) / 180)) / (512 * 2 ** zoom);
  useMap.setState({ zoom, bearing: map.getBearing(), centre: [c.lng, c.lat], mpp });
}

let lastVectorDraws: boolean | null = null;
/** The sea as vector Topo prints it (style colour land_sea), and the template's own background. */
const VECTOR_SEA = new URLSearchParams(location.search).get('bg') ? `#${new URLSearchParams(location.search).get('bg')}` : '#d1e7f5';
const TEMPLATE_SEA = '#a9cfe1';

/** A layer's visibility; the position layers also wait for a position, so their source cuts no tiles until then. */
const shown = (id: string, basemap: Basemap, overlays: Overlays, under: boolean, vector: boolean) =>
  isVisible(id, basemap, overlays, under, vector) && (!id.startsWith('position-') || useMap.getState().position != null);

function applyVisibility() {
  if (!map || !wired || !styled) return;
  const { basemap, overlays } = useApp.getState();
  const vector = vectorDraws();
  lastVectorDraws = vector;
  const from = basemap === 'aerial' ? wired.rasterFrom.aerial : basemap === 'osm' ? undefined : wired.rasterFrom.topo;
  // Hysteresis, so a pinch around the boundary does not reload the vector detail.
  const z = map.getZoom();
  under = from != null && z >= from + (under ? 0.5 : 1);
  for (const l of map.getStyle().layers) {
    if (l.id === TOPO_LAYER) continue;
    const want = shown(l.id, basemap, overlays, under, vector) ? 'visible' : 'none';
    if (map.getLayoutProperty(l.id, 'visibility') !== want) map.setLayoutProperty(l.id, 'visibility', want);
  }
  map.setMaxZoom(MAX_ZOOM[basemap]);
  // Vector Topo leaves bare paper transparent: beneath it, and beyond the
  // packs, the map is the packs' own sea tint.
  if (map.getLayer('background')) map.setPaintProperty('background', 'background-color', basemap === 'topo' && vector ? VECTOR_SEA : TEMPLATE_SEA);
  if (basemap === 'topo') {
    // Where vector Topo cannot draw (the whole country, as a first visit opens), its megabyte of
    // renderer waits for what is on screen: `topoWhenIdle` starts it once DOC is in.
    if (topoSoon || vector) void ensureTopo();
  } else if (map.getLayer(TOPO_LAYER)) map.removeLayer(TOPO_LAYER);
  // Workers started for a layer that was then never asked for.
  else if (!topoLayer && !topoAdding) stopTopoWorkers();
  map.getCanvas().style.background = basemap === 'aerial' ? '#061a2c' : '';
}

async function ensureTopo() {
  if (!map || !wired || map.getLayer(TOPO_LAYER) || topoAdding || useMap.getState().topoError) return;
  topoAdding = true;
  try {
    const { createTopoLayer } = await import('./topoLayer');
    const layer =
      topoLayer ??
      (topoLayer = await createTopoLayer(map, TOPO_LAYER, (topo) => {
        console.info(`vector Topo: ${topo.backend}, pack ${(topo.pointer.bytes / 1e6).toFixed(1)} MB`);
        useMap.setState({ topo });
      }, (topoStatus) => useMap.setState({ topoStatus }), background));
    if (useApp.getState().basemap === 'topo' && !map.getLayer(TOPO_LAYER)) map.addLayer(layer, wired.topoBefore);
  } catch (e) {
    console.error(e);
    useMap.setState({ topoError: String((e as Error).message ?? e) });
  } finally {
    topoAdding = false;
  }
}
let topoLayer: maplibregl.CustomLayerInterface | null = null;
/** Resolves once vector Topo may fetch ahead of need: at once, except on a slow link (see `startData`). */
let background: Promise<void> = Promise.resolve();

/** MapLibre's worker fetches and parses the layer itself (maplibre.worker.ts). The URL stays live in case it fetches again. */
function setDoc(kind: DocKind, data: Blob) {
  pendingDoc.set(kind, docUrl(URL.createObjectURL(data)));
  flushDoc();
}

/** Hand DOC layers to their sources, which exist once the style has loaded (before its tiles have). */
function flushDoc() {
  for (const [kind, url] of pendingDoc) {
    const src = map?.getSource(`doc-${kind}`) as maplibregl.GeoJSONSource | undefined;
    if (!src) continue;
    src.setData(url);
    pendingDoc.delete(kind);
  }
}

/** Start vector Topo once the page is idle after DOC loads, so it is ready by the time anyone zooms in. */
function topoWhenIdle() {
  if (topoSoon) return;
  const go = () => {
    topoSoon = true;
    // Before the style loads, its handler starts it.
    if (styled && useApp.getState().basemap === 'topo') void ensureTopo();
  };
  if ('requestIdleCallback' in window) requestIdleCallback(go, { timeout: 3000 });
  else setTimeout(go, 500);
}

function applySelection() {
  if (!map) return;
  const id = useApp.getState().selectedTrack ?? '';
  for (const l of ['doc-track-selected-casing', 'doc-track-selected']) if (map.getLayer(l)) map.setFilter(l, ['==', ['get', 'assetId'], id]);
}

let walkLine: LngLat[][] | null = null;
/** Draw a DOC walk's line as the selected line (null clears it). */
export function showWalkLine(lines: LngLat[][] | null) {
  walkLine = lines;
  applyWalkLine();
}
function applyWalkLine() {
  const src = map?.getSource(WALK_SOURCE) as maplibregl.GeoJSONSource | undefined;
  src?.setData({ type: 'FeatureCollection', features: walkLine ? [{ type: 'Feature', properties: {}, geometry: { type: 'MultiLineString', coordinates: walkLine } }] : [] });
}

let starting: Promise<void> | null = null;

/**
 * Opening where vector Topo draws, what it needs (its renderer is the largest download) starts
 * with the app's own requests instead of after the map and its style are made.
 */
if (opensOnVector()) {
  bootTopo((startCamera()?.zoom ?? 0) < OVERVIEW_BELOW);
  void import('./topoLayer').catch(() => {});
}

/** Started on import, before React first renders: the data worker needs only the release. */
const releasing = api.release();
releasing.then((release) => (background = startData(release, setDoc, topoWhenIdle)), () => {});
const metadata = releasing.then((release) => Promise.all(release.layers.map(async (r) => [r.id, await api.layer(r)] as const)));
metadata.catch(() => {});

/** Build the map once; React's development double-mount calls this twice. */
export function start(container: HTMLElement) {
  starting ??= build(container);
  return starting;
}

async function build(container: HTMLElement) {
  registerDemFill();
  registerDocJson();
  try {
    const release = await releasing;
    const layers = new Map(await metadata);
    useMap.setState({ release, layers });
    wired = buildStyle(layers);
    // Hidden in the style itself: MapLibre fetches tiles for every visible layer as soon as it loads.
    const { basemap, overlays } = useApp.getState();
    const vector = vectorDraws(startMpp());
    for (const l of wired.style.layers) l.layout = { ...l.layout, visibility: shown(l.id, basemap, overlays, false, vector) ? 'visible' : 'none' } as never;
    const saved = savedCamera();
    map = new maplibregl.Map({
      container,
      style: wired.style,
      bounds: saved ? undefined : MAINLAND,
      fitBoundsOptions: { padding: 16 },
      center: saved?.center,
      zoom: saved?.zoom,
      bearing: saved?.bearing ?? 0,
      minZoom: 4,
      maxZoom: MAX_ZOOM[useApp.getState().basemap],
      maxBounds: LIMITS,
      maxPitch: 0,
      hash: 'map',
      attributionControl: false,
      // Rotation stays available on desktop (right-drag) and touch (twist).
      pitchWithRotate: false,
      dragRotate: true,
      fadeDuration: 0,
      cancelPendingTileRequestsWhileZooming: true,
      // The style is built here from a checked-in template; validating it cost ~0.9 s on a 4x-slowed CPU.
      validateStyle: false,
    });
    const m = map;
    // The camera now, not the store's placeholder: style.load picks the basemap's layers from it.
    report();
    // For diagnosing the map from the console.
    (globalThis as { __map?: MlMap }).__map = m;
    m.touchPitch.disable();
    m.once('styledata', () => m.hasImage('doc-tent') || addTent(m));
    m.on('styledata', flushDoc);
    // Layers can be shown, hidden and added once the style itself has loaded; its tiles needn't have.
    m.once('style.load', () => {
      styled = true;
      applyVisibility();
      applySelection();
      applyWalkLine();
    });
    m.on('load', () => {
      applyVisibility();
      report();
      useMap.setState({ ready: true });
    });
    // A context loss (or MapLibre restarting its workers) rebuilds the style without custom layers.
    m.on('webglcontextrestored', () => {
      const again = () => {
        if (!m.isStyleLoaded()) return void m.once('styledata', again);
        if (!m.hasImage('doc-tent')) addTent(m);
        applyVisibility();
        applySelection();
      };
      again();
    });
    m.on('move', report);
    m.on('zoomend', applyVisibility);
    m.on('moveend', () => {
      const c = m.getCenter();
      localStorage.setItem(CAMERA_KEY, JSON.stringify({ center: [c.lng, c.lat], zoom: m.getZoom(), bearing: m.getBearing() }));
    });
    m.on('click', onClick);
    // Flip between vector Topo and OSM as soon as the layer's state (or, before it starts, the zoom) says so.
    useMap.subscribe((s, prev) => {
      if ((s.topoStatus !== prev.topoStatus || s.mpp !== prev.mpp || s.topoError !== prev.topoError) && vectorDraws() !== lastVectorDraws) applyVisibility();
    });
    useApp.subscribe((s, prev) => {
      if (s.basemap !== prev.basemap || s.overlays !== prev.overlays) applyVisibility();
      if (s.selectedTrack !== prev.selectedTrack) applySelection();
    });
  } catch (e) {
    console.error(e);
    useMap.setState({ error: String((e as Error).message ?? e) });
  }
}

/** Taps hit a finger-sized box: huts and campsites win over tracks (MapCamera.hitTest). */
function onClick(e: maplibregl.MapMouseEvent) {
  if (!map) return;
  const r = 22;
  const box: [maplibregl.PointLike, maplibregl.PointLike] = [[e.point.x - r, e.point.y - r], [e.point.x + r, e.point.y + r]];
  const layers = (ids: string[]) => ids.filter((id) => map!.getLayer(id) && map!.getLayoutProperty(id, 'visibility') !== 'none');
  const nearest = (fs: maplibregl.MapGeoJSONFeature[]) =>
    fs.sort((a, b) => {
      const d = (f: maplibregl.MapGeoJSONFeature) => {
        const g = f.geometry as GeoJSON.Point;
        if (g.type !== 'Point') return 0;
        const p = map!.project(g.coordinates as [number, number]);
        return (p.x - e.point.x) ** 2 + (p.y - e.point.y) ** 2;
      };
      return d(a) - d(b);
    })[0];
  const point = nearest(map.queryRenderedFeatures(box, { layers: layers(['doc-hut', 'doc-hut-label', 'doc-campsite']) }));
  const track = point ? undefined : map.queryRenderedFeatures(box, { layers: layers(['doc-track-overview', 'doc-track', 'doc-track-tramp', 'doc-track-route', 'doc-track-label']) })[0];
  const f = point ?? track;
  const app = useApp.getState();
  if (!f) {
    if (app.stack.length > 1) app.home();
    return;
  }
  const assetId = f.properties.assetId as string;
  app.selectTrack(track ? assetId : null);
  app.open({ page: 'doc', id: `doc:${assetId}` });
}

export function flyTo(at: LngLat, zoom = 14) {
  if (!map) return;
  // Keep a closer zoom the user chose, but never jump in further than asked.
  const z = map.getZoom() > zoom && map.getBounds().contains(at) ? map.getZoom() : zoom;
  map.flyTo({ center: at, zoom: z, padding: padding(0), essential: true, maxDuration: 2500 });
}

export function frame(bounds: [number, number, number, number], maxZoom = 15) {
  map?.fitBounds(bounds, { padding: padding(), maxZoom, essential: true, maxDuration: 2500 });
}

export function resetNorth() {
  map?.easeTo({ bearing: 0, duration: 300 });
}

export function zoomBy(delta: number) {
  map?.easeTo({ zoom: map.getZoom() + delta, duration: 250 });
}

export function setPosition(p: { at: LngLat; accuracy: number } | null) {
  const had = useMap.getState().position != null;
  useMap.setState({ position: p });
  if (had !== (p != null)) applyVisibility();
  const src = map?.getSource('position') as maplibregl.GeoJSONSource | undefined;
  if (!src) return;
  if (!p) return src.setData({ type: 'FeatureCollection', features: [] });
  const r0 = p.accuracy / ((40075016.686 * Math.cos((p.at[1] * Math.PI) / 180)) / 512);
  src.setData({ type: 'FeatureCollection', features: [{ type: 'Feature', properties: { r0, fresh: true }, geometry: { type: 'Point', coordinates: p.at } }] });
}

/** Start following the device's position, centring on the first fix; a second press re-centres. */
export function locate() {
  const known = useMap.getState().position;
  if (known) flyTo(known.at, 14);
  if (watchId != null || !('geolocation' in navigator)) return;
  useMap.setState({ locating: true });
  let first = !known;
  watchId = navigator.geolocation.watchPosition(
    (pos) => {
      const at: LngLat = [pos.coords.longitude, pos.coords.latitude];
      setPosition({ at, accuracy: pos.coords.accuracy });
      if (first) flyTo(at, 14);
      first = false;
    },
    () => {
      useMap.setState({ locating: false });
      if (watchId != null) navigator.geolocation.clearWatch(watchId);
      watchId = null;
    },
    { enableHighAccuracy: true, maximumAge: 10000 },
  );
}

export const visibleBounds = () => map?.getBounds().toArray().flat() as [number, number, number, number] | undefined;
export type { Basemap, Overlays };
