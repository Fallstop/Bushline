// The one MapLibre map: built from the release, kept in step with the app
// state (basemap, overlays, selection), and asked by the UI to move.

import * as maplibregl from 'maplibre-gl';
import { type Map as MlMap, type LngLatBoundsLike, type PaddingOptions } from 'maplibre-gl';
import 'maplibre-gl/dist/maplibre-gl.css';
// MapLibre's worker with Bushline's additions, bundled by Vite (MapLibre's own lookup assumes its dist folder layout).
import workerUrl from './maplibre.worker.ts?worker&url';
import { create } from 'zustand';
import * as api from '../lib/api';
import { loadData, wantPlaces } from '../lib/data';
import { linkIsSlow } from '../lib/link';
import type { LngLat } from '../lib/geo';
import type { DatasetInfo, DocKind } from '../lib/types';
import { useApp, type Basemap, type Overlays } from '../state/store';
import { docUrl } from './docScheme';
import { buildStyle, isVisible, MAX_ZOOM, type Wired } from './style';
import { addTent, registerDemFill, registerDocJson } from './symbols';
import { bootTopo, OVERVIEW_BELOW, OVERVIEW_MAX_UPP } from './topoBoot';
import type { TopoInfo, TopoStatus } from './topoLayer';

maplibregl.setWorkerUrl(workerUrl);

const MAINLAND: LngLatBoundsLike = [166.4, -47.3, 178.6, -34.4];
const LIMITS: LngLatBoundsLike = [[163, -49], [182, -32]];
const TOPO_LAYER = 'topo-vector';
const CAMERA_KEY = 'bushline-camera';
/** Vector Topo draws from about z8 on a 3x phone (z10 on a desktop), so below this its start can wait. */
// Topo250 reaches the whole country, so vector Topo is wanted at any zoom.
const TOPO_EAGER_ZOOM = 0;

/** What the UI shows about the map and its data. */
interface MapState {
  ready: boolean;
  error: string | null;
  release: api.Release | null;
  layers: Map<string, api.LayerJson>;
  datasets: DatasetInfo[];
  /** Every dataset has loaded, or one failed. */
  dataDone: boolean;
  topo: TopoInfo | null;
  topoError: string | null;
  /** What vector Topo is doing (see `TopoStatus`); null until it starts. */
  topoStatus: TopoStatus | null;
  zoom: number;
  bearing: number;
  centre: LngLat;
  /** Metres per CSS pixel at the centre. */
  mpp: number;
  position: { at: LngLat; accuracy: number } | null;
  locating: boolean;
}

export const useMap = create<MapState>(() => ({
  ready: false,
  error: null,
  release: null,
  layers: new Map(),
  datasets: [],
  dataDone: false,
  topo: null,
  topoError: null,
  topoStatus: null,
  zoom: 5,
  bearing: 0,
  centre: [172.5, -41],
  mpp: 1000,
  position: null,
  locating: false,
}));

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

function savedCamera(): { center: LngLat; zoom: number; bearing: number } | null {
  try {
    const c = JSON.parse(localStorage.getItem(CAMERA_KEY) ?? 'null');
    return c && Array.isArray(c.center) ? c : null;
  } catch {
    return null;
  }
}

function report() {
  if (!map) return;
  const c = map.getCenter();
  const zoom = map.getZoom();
  const mpp = (40075016.686 * Math.cos((c.lat * Math.PI) / 180)) / (512 * 2 ** zoom);
  useMap.setState({ zoom, bearing: map.getBearing(), centre: [c.lng, c.lat], mpp });
}

/** Ground metres per device pixel past which vector Topo stops, before the layer has started and can say exactly. */
const VECTOR_WIDEST_UPP = OVERVIEW_MAX_UPP;

/**
 * Whether vector Topo is what the map shows. There is no raster under it: where it cannot draw
 * (zoomed out past its coarsest level, off the pack, or failed) the map is OSM, and says so.
 */
export function vectorDraws(mpp = useMap.getState().mpp): boolean {
  const { topoStatus: s, topoError } = useMap.getState();
  if (topoError) return false;
  if (s && s.state !== 'starting') return s.state !== 'too-wide' && s.state !== 'outside' && s.state !== 'failed';
  // Before the layer has started: the same camera test, from the zoom.
  return mpp / (window.devicePixelRatio || 1) <= (s?.widestUpp ?? VECTOR_WIDEST_UPP);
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
    if (topoSoon || z >= TOPO_EAGER_ZOOM) void ensureTopo();
  } else if (map.getLayer(TOPO_LAYER)) map.removeLayer(TOPO_LAYER);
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

/** DOC and place names load in a worker while the map starts. */
function startData(release: api.Release) {
  const doc = release.datasets?.find((d) => d.id === 'doc');
  const places = release.datasets?.find((d) => d.id === 'places');
  const load = () =>
    loadData(
      { doc, places },
      {
        layer: setDoc,
        dataset: (info) => {
          useMap.setState((s) => ({ datasets: [...s.datasets.filter((d) => d.id !== info.id), info] }));
          if (info.id === 'doc') topoWhenIdle();
        },
        error: (message) => {
          console.error('data', message);
          useMap.setState({ dataDone: true });
          topoWhenIdle();
        },
        loaded: () => {
          console.info('DOC data and place names loaded');
          useMap.setState({ dataDone: true });
        },
      },
    );
  // On a slow link DOC's megabyte and a half would share it with vector Topo's renderer and first
  // tiles, so it follows them, unless the visit is for a DOC page (a shared ?doc= link).
  const basemapFirst = opensOnVector() && linkIsSlow() && !new URLSearchParams(location.search).has('doc');
  if (basemapFirst) {
    afterBasemap(load, 15000);
    // And vector Topo's guesses at what comes next follow DOC.
    background = new Promise((resolve) => {
      const stop = useMap.subscribe((s) => (s.dataDone || s.datasets.some((d) => d.id === 'doc')) && done());
      const t = setTimeout(done, 30000);
      function done() {
        clearTimeout(t);
        stop();
        resolve();
      }
    });
  } else load();
  if (!doc) topoWhenIdle();
  // Place names (a megabyte, only for search) wait for the basemap on any link; search asks for them at once.
  if (opensOnVector()) afterBasemap(wantPlaces, 20000);
  else wantPlaces();
}

/** Whether the map opens on a view vector Topo draws. */
const opensOnVector = () => useApp.getState().basemap === 'topo' && vectorDraws(startMpp());

/** Run `go` once vector Topo has its first view in (or cannot draw one, or is no longer the basemap), or after `timeout` ms. */
function afterBasemap(go: () => void, timeout: number) {
  const settled = () => {
    const { topoStatus: s, topoError } = useMap.getState();
    return !!topoError || (s != null && s.state !== 'starting' && s.state !== 'loading') || useApp.getState().basemap !== 'topo';
  };
  if (settled()) return go();
  let ran = false;
  const done = () => {
    if (ran) return;
    ran = true;
    clearTimeout(t);
    stop.forEach((f) => f());
    go();
  };
  const stop = [useMap.subscribe(() => settled() && done()), useApp.subscribe(() => settled() && done())];
  const t = setTimeout(done, timeout);
}

function applySelection() {
  if (!map) return;
  const id = useApp.getState().selectedTrack ?? '';
  for (const l of ['doc-track-selected-casing', 'doc-track-selected']) if (map.getLayer(l)) map.setFilter(l, ['==', ['get', 'assetId'], id]);
}

let starting: Promise<void> | null = null;

/** The camera the map opens at: from the link, else the saved one, else none (the whole country). */
function startCamera() {
  const hash = location.hash.match(/map=([\d.]+)\/(-?[\d.]+)\/(-?[\d.]+)/);
  return hash ? { zoom: +hash[1], center: [+hash[3], +hash[2]] as LngLat } : savedCamera();
}

/** Metres per CSS pixel the map opens at. */
function startMpp() {
  const start = startCamera();
  return start ? (40075016.686 * Math.cos((start.center[1] * Math.PI) / 180)) / (512 * 2 ** start.zoom) : 1e6;
}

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
releasing.then(startData, () => {});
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
