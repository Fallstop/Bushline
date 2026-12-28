// The one MapLibre map: built from the release, kept in step with the app
// state (basemap, overlays, selection), and asked by the UI to move.

import * as maplibregl from 'maplibre-gl';
import { type Map as MlMap, type LngLatBoundsLike, type PaddingOptions } from 'maplibre-gl';
import 'maplibre-gl/dist/maplibre-gl.css';
// Bundle the standard MapLibre worker under a content-addressed URL for offline use.
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url';
import { observePosition } from '../lib/positions';
import * as api from '../lib/api';
import { mapLink } from '../lib/mapLinks';
import type { DocKind } from '../lib/types';
import { distance, formatLatLon, type LngLat } from '../lib/geo';
import { placeRow } from '../planner/library';
import { showSaved, submitPoint } from '../planner/navigation';
import { setPoint, usePlan } from '../planner/plan';
import { summary, type Waypoint } from '../planner/model';
import { mountTrips } from './tripLayers';
import { attachLayers } from '../custom/catalog';
import type { Quad } from '../custom/model';
import { currentPage, useApp, type Basemap, type Detent, type Overlays, type Page } from '../state/store';
import { localRequests, registerLocalTiles } from './localTiles';
import { countryOverview } from './countryOverview';
import { startData } from './mapData';
import { CAMERA_KEY, opensOnVector, savedCamera, startCamera, startMpp, useMap, vectorDraws } from './mapState';
import { buildStyle, isVisible, MAX_ZOOM, WALK_SOURCE, type Wired } from './style';
import { addTent, registerDemFill, registerDocTiles } from './symbols';
import { openTopo } from './topoAhead';
import { offerCanvas, resetTopoBoot, stopTopoWorkers } from './topoBoot';
import { createTopoLayer, type VectorLayer } from './topoLayer';

maplibregl.setWorkerUrl(workerUrl);

export { useMap, vectorDraws };

const MAINLAND: LngLatBoundsLike = [166.3, -47.4, 178.7, -34.3];
// Constrain the centre. A whole-viewport constraint would set the minimum zoom
// from the longest side and crop the islands in landscape.
function mainlandCentre(at: maplibregl.LngLat, zoom: number) {
  const longitude = at.lng < -90 ? at.lng + 360 : at.lng;
  const x = Math.max(163, Math.min(182, longitude)), y = Math.max(-49, Math.min(-32, at.lat));
  return { center: x === at.lng && y === at.lat ? at : new maplibregl.LngLat(x,y), zoom };
}
let constrained = false;
const TOPO_LAYER = 'topo-vector';
let map: MlMap | null = null;
let wired: Wired | null = null;
let under = false;
let topoAdding = false;
/** Set once DOC is on the map: vector Topo then starts even before it can draw. */
let topoSoon = false;
/** The style has loaded (`isStyleLoaded` also waits for every tile, including the DOC overlays). */
let styled = false;
/** Avoid caching empty tiles while data loads or a missing overlay is retried. */
const readyDoc = new Set<string>();
let releasePosition: (() => void) | undefined;
/** Pixels the sheet covers, so framing keeps things in the visible part. */
let cover = { top: 0, bottom: 0, left: 0, right: 0 };

export const getMap = () => map;

type Fit = (m: MlMap, animate: boolean) => void;
type Panel = { page: Page; detent: Detent; bottom: number };
function currentPanel(): Panel {
  const app = useApp.getState();
  return { page: currentPage(app), detent: app.detent, bottom: cover.bottom };
}
function grewOrShrank(panel: Panel) {
  const app = useApp.getState();
  return panel.bottom !== cover.bottom && panel.page === currentPage(app) && panel.detent === app.detent;
}

let refit: { move: Fit; centre: maplibregl.LngLat; zoom: number; bearing: number; panel: Panel } | undefined;

// A result stays framed through rotation until a gesture or another camera command.
function rememberFit(m: MlMap, move: Fit, panel = currentPanel()) {
  refit = { move, centre: m.getCenter(), zoom: m.getZoom(), bearing: m.getBearing(), panel };
  if (grewOrShrank(panel)) resizeFocus();
}

function releaseFrame() {
  linkedDoc = undefined;
  refit = undefined;
  pendingFocus = undefined;
  releaseFirstView?.();
  focusVersion++;
  cancelRefine();
}

let resizing = 0;
function resizeFocus() {
  cancelAnimationFrame(resizing);
  resizing = requestAnimationFrame(() => {
    if (!map || !refit || map.isMoving() || cover.bottom >= window.innerHeight - 100) return;
    const { move } = refit;
    move(map, false);
    rememberFit(map, move);
  });
}

export function setCover(p: Partial<typeof cover>) {
  const old = cover;
  cover = { ...cover, ...p };
  // On a change of layout keep a hand-panned view at the same visible point.
  // Opening a drawer alone leaves the underlying map still.
  if (!map || map.isMoving()) return;
  // A short loading header may grow into a half-height guide after the
  // first fit. Re-frame when that same panel settles, even without a resize.
  if (refit && (old.left !== cover.left || grewOrShrank(refit.panel))) return resizeFocus();
  if (old.left === cover.left) return;
  const c = map.project(map.getCenter());
  map.jumpTo({center:map.unproject([c.x + (old.left - cover.left) / 2, c.y + (cover.bottom - old.bottom) / 2])});
}

/** Ground at the centre of the uncovered viewport, for search and nearby distances. */
export function visibleCentre(): LngLat {
  if (!map) return useMap.getState().centre;
  const p = padding(0);
  return map.unproject([(map.getContainer().clientWidth + p.left - p.right)/2,
    (map.getContainer().clientHeight + p.top - p.bottom)/2]).wrap().toArray() as LngLat;
}

/** Start an overlay within reach of the four handles, preserving the image's
 * aspect ratio. Use an estimated peek height when opening from a full sheet. */
export function imageFrame(width: number, height: number): Quad {
  if (!map) throw new Error('Wait for the map to open.');
  const { clientWidth:w, clientHeight:h } = map.getContainer();
  const side = cover.left > 0 ? Math.min(84,(w - cover.left)*0.22) : 40;
  const l = cover.left + side, r = w - cover.right - side;
  const t = cover.top + 108, b = h - Math.min(cover.bottom, 186) - 72;
  const scale = Math.min((r-l)/width,(b-t)/height);
  if (scale <= 0) throw new Error('Close the keyboard to make room for the map.');
  const x = (l+r)/2, y = (t+b)/2, dx = scale*width/2, dy = scale*height/2;
  return [[x-dx,y-dy],[x+dx,y-dy],[x+dx,y+dy],[x-dx,y+dy]].map(([px,py]) =>
    map!.unproject([px,py]).wrap().toArray() as LngLat) as Quad;
}

const padding = (extra = 48): Required<PaddingOptions> => ({
  top: cover.top + extra + 64,
  bottom: cover.bottom + extra,
  left: cover.left + extra,
  right: cover.right + extra,
});

function report() {
  if (!map) return;
  const c = map.getCenter().wrap();
  const zoom = map.getZoom();
  const mpp = (40075016.686 * Math.cos((c.lat * Math.PI) / 180)) / (512 * 2 ** zoom);
  useMap.setState({ zoom, bearing: map.getBearing(), centre: [c.lng, c.lat], mpp });
}

let lastVectorDraws: boolean | null = null;
let lastGaps = false;
const topoGaps = () => {
  const s = useMap.getState().topoStatus;
  return !!s?.tiles.unavailable && (s.state === 'drawing' || s.state === 'loading');
};
/** The sea as vector Topo prints it (style colour land_sea), and the template's own background. */
const VECTOR_SEA = new URLSearchParams(location.search).get('bg') ? `#${new URLSearchParams(location.search).get('bg')}` : '#d1e7f5';
const TEMPLATE_SEA = '#a9cfe1';

/** The DOC and location sources stay idle until they have something to draw. */
function shown(layer: maplibregl.LayerSpecification, basemap: Basemap, overlays: Overlays, under: boolean, vector: boolean, gaps = false) {
  if ('source' in layer && typeof layer.source === 'string' && layer.source.startsWith('doc-') && !readyDoc.has(layer.source)) return false;
  return isVisible(layer.id, basemap, overlays, under, vector, gaps) && (!layer.id.startsWith('position-') || useMap.getState().position != null);
}

function applyVisibility() {
  if (!map || !wired || !styled) return;
  const { basemap, overlays } = useApp.getState();
  const vector = vectorDraws();
  lastVectorDraws = vector;
  lastGaps = topoGaps();
  const from = basemap === 'aerial' ? wired.rasterFrom.aerial : basemap === 'osm' ? undefined : wired.rasterFrom.topo;
  // Hysteresis, so a pinch around the boundary does not reload the vector detail.
  const z = map.getZoom();
  under = from != null && z >= from + (under ? 0.5 : 1);
  for (const l of wired.style.layers) {
    if (l.id === TOPO_LAYER) continue;
    const want = shown(l, basemap, overlays, under, vector, lastGaps) ? 'visible' : 'none';
    if (map.getLayoutProperty(l.id, 'visibility') !== want) map.setLayoutProperty(l.id, 'visibility', want);
  }
  map.setMaxZoom(MAX_ZOOM[basemap]);
  // Don't colour missing land like water when OSM is also uncached.
  const paper = basemap === 'topo' && lastGaps ? '#e8e5de' : basemap === 'topo' && vector ? VECTOR_SEA : TEMPLATE_SEA;
  if (map.getLayer('background')) map.setPaintProperty('background', 'background-color', paper);
  if (basemap === 'topo') {
    // Where vector Topo cannot draw (the whole country, as a first visit opens), its megabyte of
    // renderer waits for what is on screen: `topoWhenIdle` starts it once DOC is in.
    if (topoSoon || vector) void ensureTopo();
  } else if (map.getLayer(TOPO_LAYER)) map.removeLayer(TOPO_LAYER);
  // Workers started for a layer that was then never asked for.
  else if (!topoLayer && !topoAdding) stopTopoWorkers();
  map.getCanvas().style.background = basemap === 'aerial' ? '#061a2c' : '';
}

let topoLayer: VectorLayer | undefined;
let topoLife = new AbortController();

async function ensureTopo() {
  if (!styled || !map || !wired || map.getLayer(TOPO_LAYER) || topoAdding || useMap.getState().topoError) return;
  const {signal} = topoLife;
  topoAdding = true;
  try {
    if (!topoLayer) {
      const layer = await createTopoLayer(map, TOPO_LAYER, signal, (topo) => {
        console.info(`vector Topo: ${topo.backend}, pack ${(topo.pointer.bytes / 1e6).toFixed(1)} MB`);
        useMap.setState({ topo });
      }, (topoStatus) => useMap.setState({ topoStatus }), background);
      if (signal.aborted) return;
      topoLayer = layer;
    }
    if (!releaseFirstView && useApp.getState().basemap === 'topo' && !map.getLayer(TOPO_LAYER)) map.addLayer(topoLayer, wired.topoBefore);
  } catch (e) {
    if (signal.aborted) return;
    console.warn('Cannot initialise vector Topo',e);
    useMap.setState({ topoError: String((e as Error).message ?? e) });
  } finally {
    if (!signal.aborted) topoAdding = false;
  }
}

function discardTopo() {
  if (styled && map?.getLayer(TOPO_LAYER)) map.removeLayer(TOPO_LAYER);
  topoLife.abort();
  topoLife = new AbortController();
  topoLayer = undefined;
  topoAdding = false;
  resetTopoBoot();
  useMap.setState({topo:null,topoStatus:null,topoError:null});
}

/** Retry failed ranges cheaply. Only a failed layer needs new workers and a new device. */
export function retryTopo() {
  const {topoStatus,topoError} = useMap.getState();
  if (topoError || topoStatus?.state === 'failed') {
    discardTopo();
    if (useApp.getState().basemap === 'topo') void ensureTopo();
  } else topoLayer?.retry();
}
/** Resolves once vector Topo may fetch ahead of need: at once, except on a slow link (see `startData`). */
let background: Promise<void> = Promise.resolve();

function setDoc(kind: DocKind | null) {
  if (!kind) {
    readyDoc.clear();
    applyVisibility();
    return;
  }
  const source = 'doc-' + kind;
  readyDoc.add(source);
  if (!map || !wired || !styled) return;
  const { basemap, overlays } = useApp.getState();
  const vector = vectorDraws();
  for (const layer of wired.style.layers) {
    if ('source' in layer && layer.source === source && shown(layer,basemap,overlays,under,vector)) {
      map.setLayoutProperty(layer.id, 'visibility','visible');
    }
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
  if (!map || !styled) return;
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
  if (!styled) return;
  const src = map?.getSource(WALK_SOURCE) as maplibregl.GeoJSONSource | undefined;
  src?.setData({ type: 'FeatureCollection', features: walkLine ? [{ type: 'Feature', properties: {}, geometry: { type: 'MultiLineString', coordinates: walkLine } }] : [] });
}

let starting: Promise<void> | null = null;

/**
 * Opening where vector Topo draws, what it needs (its renderer is the largest download) starts
 * with the app's own requests instead of after the map and its style are made.
 */
if (opensOnVector()) {
  // Already under way where index.html could start it.
  openTopo();
} else {
  // MapLibre's own worker draws what is on screen: its script downloads while the app draws itself,
  // not once the map is made.
  maplibregl.prewarm();
  // It asks for the letters of its labels only on reading a tile.
  fetch('/glyphs/Noto Sans Medium/0-255.pbf').catch(() => {});
}

// Start on import. If a layer fails, retain other verified metadata and the
// already running search worker. A second attempt uses the same release.
let edition: api.Release | undefined;
const descriptors = new Map<string, Promise<api.LayerJson>>();
async function catalogue() {
  if (!edition) {
    try {
      const r = await api.release();
      if (r.schemaVersion !== 1 || !Array.isArray(r.layers) || !r.layers.length) throw Error('Invalid map catalogue');
      background = startData(r, setDoc, topoWhenIdle);
      edition = r;
    } catch (error) {
      useMap.setState({ availability: { doc: 'failed', 'doc-guide': 'failed', places: 'failed' } });
      throw error;
    }
  }
  const layers = await Promise.all(edition.layers.map(async r => {
    let entry = descriptors.get(r.id);
    if (!entry) {
      entry = api.layer(r).catch(error => {
        descriptors.delete(r.id);
        throw error;
      });
      descriptors.set(r.id,entry);
    }
    return [r.id,await entry] as const;
  }));
  return {release:edition,layers:new Map(layers)};
}
const initialCatalogue = catalogue();
initialCatalogue.catch(() => {});

let host: HTMLElement | undefined;
/** Build the map once; React's development double-mount calls this twice. */
export function start(container: HTMLElement) {
  if (!starting) {
    host = container;
    registerDemFill();
    registerDocTiles();
    window.addEventListener('online',retryMap);
    starting = build(container,initialCatalogue);
  }
  return starting;
}

/** Preserve the requested place, open pages, draft and recording on retry. */
export function retryMap() {
  if (!host || !useMap.getState().error || map) return;
  // Its script may have failed with the rest.
  maplibregl.clearPrewarmedResources();
  useMap.setState(edition ? {error:null} : {error:null,availability:{doc:'loading', 'doc-guide':'loading', places:'loading'}});
  host.replaceChildren();
  starting = build(host,catalogue());
}

async function build(container: HTMLElement, loading: ReturnType<typeof catalogue>) {
  try {
    const { release, layers } = await loading;
    useMap.setState({ release, layers });
    await registerLocalTiles(release.release, () => {
      if (!styled || !map) return;
      for (const id of ['vector','satellite','imagery','imagery-fallback','dem']) {
        if (map.getSource(id)) map.refreshTiles(id);
      }
    });
    wired = buildStyle(layers);
    // Hidden in the style itself: MapLibre fetches tiles for every visible layer as soon as it loads.
    const { basemap, overlays } = useApp.getState();
    const vector = vectorDraws(startMpp());
    for (const l of wired.style.layers) l.layout = { ...l.layout, visibility: shown(l, basemap, overlays, false, vector) ? 'visible' : 'none' } as never;
    const saved = savedCamera();
    const initial = startCamera();
    constrained = withinLimits(initial?.center);
    map = new maplibregl.Map({
      container,
      style: wired.style,
      transformRequest: localRequests(countryOverview(layers.get('osm'))),
      bounds: saved ? undefined : MAINLAND,
      fitBoundsOptions: { padding: countryPadding() },
      center: saved?.center,
      zoom: saved?.zoom,
      bearing: saved?.bearing ?? 0,
      minZoom: 3,
      maxZoom: MAX_ZOOM[useApp.getState().basemap],
      transformConstrain: constrained ? mainlandCentre : undefined,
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
    offerCanvas(m.getCanvas());
    if (!initial) rememberFit(m, fitCountry);
    m.on('resize', resizeFocus);
    // The camera now, not the store's placeholder: style.load picks the basemap's layers from it.
    report();
    // For diagnosing the map from the console.
    (globalThis as { __map?: MlMap }).__map = m;
    m.touchPitch.disable();
    m.once('styledata', () => m.hasImage('doc-tent') || addTent(m));
    // Layers can be shown, hidden and added once the style itself has loaded; its tiles needn't have.
    let unmountTrips: (() => void) | undefined;
    let unmountLayers: (() => void) | undefined;
    m.on('style.load', () => {
      styled = true;
      if (!m.hasImage('doc-tent')) addTent(m);
      unmountTrips?.();
      unmountLayers?.();
      applyVisibility();
      applySelection();
      applyWalkLine();
      unmountTrips = mountTrips(m);
      unmountLayers = attachLayers(m);
      const { position } = useMap.getState();
      if (position) setPosition(position);
    });
    m.on('load', () => {
      applyVisibility();
      report();
      useMap.setState({ ready: true });
    });
    // A context loss (or MapLibre restarting its workers) rebuilds the style without custom layers.
    m.on('webglcontextlost', () => {
      styled = false;
      unmountTrips?.();
      unmountTrips = undefined;
      discardTopo();
    });
    window.addEventListener('online', retryTopo);
    m.on('movestart', (e) => {
      if (e.originalEvent) releaseFrame();
    });
    m.on('move', () => {
      // A resize also emits move, at the same pose. A programmatic pan (e.g.
      // keyboard or a changed #map) releases the old frame immediately.
      if (refit && (refit.zoom !== m.getZoom() || refit.bearing !== m.getBearing() ||
          Math.abs(refit.centre.lng - m.getCenter().lng) > 1e-9 || Math.abs(refit.centre.lat - m.getCenter().lat) > 1e-9)) refit = undefined;
      report();
    });
    m.on('zoomend', applyVisibility);
    m.on('moveend', () => {
      const c = m.getCenter().wrap();
      try {
        localStorage.setItem(CAMERA_KEY, JSON.stringify({ center: [c.lng, c.lat], zoom: m.getZoom(), bearing: m.getBearing() }));
      } catch { /* A blocked store should never prevent moving the map. */ }
    });
    m.on('click', onClick);
    m.on('dragstart', () => { cancelRefine(); pauseFollow(); });
    function editGestures() {
      const page = currentPage(useApp.getState()).page;
      // A second tap at the same position should select the new point, including on touch
      // devices that normally turn it into a zoom. Wheel and pinch remain available.
      if (page === 'plan' || page === 'choose' || page === 'draw') m.doubleClickZoom.disable();
      else m.doubleClickZoom.enable();
    }
    editGestures();
    const pending = pendingFocus;
    pendingFocus = undefined;
    pending?.();
    // Flip between vector Topo and OSM as soon as the layer's state (or, before it starts, the zoom) says so.
    useMap.subscribe((s, prev) => {
      if ((s.topoStatus !== prev.topoStatus || s.mpp !== prev.mpp || s.topoError !== prev.topoError) && (vectorDraws() !== lastVectorDraws || topoGaps() !== lastGaps)) applyVisibility();
    });
    useApp.subscribe((s, prev) => {
      if (s.stack !== prev.stack && currentPage(s).page !== currentPage(prev).page) {
        editGestures();
        if (currentPage(s).page !== 'doc') releaseFirstView?.();
      }
      if (s.basemap !== prev.basemap || s.overlays !== prev.overlays) applyVisibility();
      if (s.selectedTrack !== prev.selectedTrack) applySelection();
    });
  } catch (e) {
    console.warn('Map unavailable', e);
    map?.remove();
    map = null;
    useMap.setState({ error: String((e as Error).message ?? e) });
  }
}

/** Taps hit a finger-sized box: huts and campsites win over tracks (MapCamera.hitTest). */
function onClick(e: maplibregl.MapMouseEvent) {
  if (!map || currentPage(useApp.getState()).page === 'draw') return;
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
  const app = useApp.getState(), page = currentPage(app);
  if (page.page === 'align') return app.setDetent('peek');
  const editing = page.page === 'plan' || page.page === 'choose';
  const plan = usePlan.getState().plan;
  if (editing && page.page === 'plan' && plan?.selected?.mode !== 'move' && plan?.selected?.mode !== 'insert') {
    // The GeoJSON worker may still be drawing the previous edit. Hit-test the current
    // points directly so a tap immediately after an undo or a move never appends a point.
    const points = usePlan.getState().preview?.points ?? [];
    let best = r*r, index = -1;
    for (let i = 0; i < points.length; i++) {
      const p = map.project(points[i].at);
      const d = (p.x-e.point.x)**2 + (p.y-e.point.y)**2;
      if (d < best || (index < 0 && d === best)) { best = d; index = i; }
    }
    if (index >= 0) {
      setPoint({ mode: 'select', index });
      app.setDetent('peek');
      return;
    }
  }
  const pin = map.getLayer('trip-saved') && nearest(map.queryRenderedFeatures(box, { layers: ['trip-saved'] }));
  const saved = pin && placeRow(pin.properties.id as string);
  const point = nearest(map.queryRenderedFeatures(box, { layers: layers(['doc-hut', 'doc-hut-label', 'doc-campsite']) }));
  const at = e.lngLat.wrap().toArray() as LngLat;
  if (editing) {
    const target: Waypoint = saved ? { ...saved.point, name: saved.name } : point && point.geometry.type === 'Point' ?
      { at: point.geometry.coordinates.slice(0, 2) as LngLat, name: point.properties.name as string, site: true } : { at };
    cancelRefine();
    submitPoint(target);
    if (page.page === 'choose') fitPlan();
    return;
  }
  if (saved) return showSaved(saved.id);
  const track = point ? undefined : map.queryRenderedFeatures(box, { layers: layers(['doc-track-overview', 'doc-track', 'doc-track-tramp', 'doc-track-route', 'doc-track-label']) })[0];
  const f = point ?? track;
  if (!f) {
    if (page.page === 'follow') return app.setDetent('peek');
    if (app.stack.length > 1) app.back();
    else {
      app.open({ page: 'place', hit: { kind: 'place', id: `pin:${at}`, at, name: 'Dropped pin', detail: formatLatLon(at) } }, 'half');
      flyTo(at, Math.max(map.getZoom(), 9));
    }
    return;
  }
  const assetId = f.properties.assetId as string;
  app.selectTrack(track ? assetId : null);
  app.open({ page: 'doc', id: `doc:${assetId}` });
}

let linkedDoc: Page | undefined;
let releaseFirstView: (() => void) | undefined;

/** A shared DOC link has an approximate point while the guide loads. Prepare
 * the renderer in parallel but avoid fetching and drawing a throwaway view.
 * A gesture, unavailable data or a slow link frees the map immediately or
 * after a short wait. Opening another page on an existing map never waits. */
function waitForSharedView(id: string) {
  const data = id.startsWith('doc-walk:') ? 'doc-guide' : 'doc';
  if (useMap.getState().availability[data] === 'absent') return;
  const start = () => {
    clearTimeout(timer);
    stop();
    releaseFirstView = undefined;
    if (styled && useApp.getState().basemap === 'topo') void ensureTopo();
  };
  const timer = setTimeout(start, 900);
  const stop = useMap.subscribe(s => {
    if (s.availability[data] === 'failed' || s.availability[data] === 'absent') start();
  });
  releaseFirstView = start;
}

/** Consume a link once. Keep the camera hash for MapLibre, but don't carry a
 * pin's name or a guide page forward as the reader moves to other places. */
export function openMapLink() {
  const url = new URL(location.href);
  const link = mapLink(url);
  if (!link) return;
  const hash = new URLSearchParams(url.hash.slice(1));
  url.searchParams.delete('doc');
  for (const key of ['pin', 'label', 'doc']) hash.delete(key);
  url.hash = hash.toString().replace(/%2F/gi, '/');
  history.replaceState(history.state, '', url);
  const app = useApp.getState();
  if (link.kind === 'doc') {
    app.open({ page: 'doc', id: link.id }, 'half');
    linkedDoc = currentPage(useApp.getState());
    if (!map && !releaseFirstView) waitForSharedView(link.id);
  } else {
    const {at, name} = link;
    app.open({ page: 'place', hit: { kind: 'place', id: `shared:${at}`, at, name: name ?? 'Shared pin', detail: formatLatLon(at) } }, 'half');
    flyTo(at, 14);
  }
}

/** Fit the actual DOC geometry when the local copy becomes available. Avoid
 * changing the view if the reader has already moved away. */
export function frameLinkedDoc(id: string, at?: LngLat, bounds?: [number, number, number, number]) {
  if (linkedDoc?.page !== 'doc' || linkedDoc.id !== id || linkedDoc !== currentPage(useApp.getState())) return;
  if (bounds) frame(bounds, 15);
  else if (at) flyTo(at, 14);
}

function withinLimits(at?: LngLat) {
  return !at || (at[0] >= 163 && at[0] <= 180 && at[1] >= -49 && at[1] <= -32);
}
let pendingFocus: (() => void) | undefined;
let focusVersion = 0;
function focus(move: Fit) {
  linkedDoc = undefined;
  const version = ++focusVersion;
  // Let the sheet settle on its new detent before measuring its cover.
  requestAnimationFrame(() => {
    if (version !== focusVersion) return;
    if (!map) pendingFocus = () => focus(move);
    else {
      refit = undefined;
      const m = map, panel = currentPanel();
      move(m, !releaseFirstView);
      releaseFirstView?.();
      const settled = () => { if (version === focusVersion) rememberFit(m, move, panel); };
      if (m.isMoving()) m.once('moveend', settled);
      else settled();
    }
  });
}
function limits(m: MlMap, constrain: boolean) {
  if (constrain === constrained) return;
  constrained = constrain;
  m.setTransformConstrain(constrain ? mainlandCentre : null);
}

function countryPadding() {
  const room = Math.min(window.innerWidth - cover.left, window.innerHeight - cover.bottom - 64);
  const margins = padding(Math.max(8, Math.min(32, room * .06)));
  // Leave room below the overview notice, even on a short landscape phone.
  margins.top = Math.max(margins.top, Math.min(112, window.innerHeight * .31));
  return margins;
}

function fitCountry(m: MlMap, animate: boolean) {
  limits(m, true);
  m.fitBounds(MAINLAND, { padding: countryPadding(), bearing: 0, maxDuration: 1400, animate });
}

export function showCountry() {
  pauseFollow();
  focus(fitCountry);
}

/** Centre a new destination without losing the detail already in view. */
export function flyTo(at: LngLat, zoom = 14, fix = false) {
  focusAt(at, zoom, fix, true);
}

/** Keep the point above the open sheet in place while changing map scale. */
export function zoomVisibleTo(zoom: number) {
  focusAt(visibleCentre(), zoom, false, false);
}

function focusAt(at: LngLat, zoom: number, fix: boolean, keepDetail: boolean) {
  if (!fix) pauseFollow();
  focus((m, animate) => {
    limits(m, withinLimits(at));
    const z = keepDetail && m.getZoom() > zoom && m.getBounds().contains(at) ? m.getZoom() : zoom;
    const p = padding(0);
    // An offset is transient. Padding persists in MapLibre and would skew future fits and shares.
    const offset: [number, number] = [(p.left - p.right) / 2, (p.top - p.bottom) / 2];
    if (animate && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
      m.flyTo({ center: at, zoom: z, offset, maxDuration: 1700 });
    } else {
      m.easeTo({ center: at, zoom: z, offset, animate: false });
    }
  });
}

/** Scrubbing only moves the camera when the resting marker is obscured.
 * A map gesture or a newer focus request cancels this one. */
export function revealProfilePoint(at: LngLat) {
  const version = focusVersion;
  const m = map;
  if (!m) return;
  const timer = setTimeout(() => {
    if (m !== map || version !== focusVersion || useMap.getState().following) return;
    const p = padding(0), { clientWidth:w, clientHeight:h } = m.getContainer();
    const { x, y } = m.project(at);
    const r = w-p.right, b = h-p.bottom;
    if (r-p.left < 48 || b-p.top < 48) return;
    if (x >= p.left+16 && x <= r-16 && y >= p.top+16 && y <= b-16 &&
        (x < r-70 || y < b-78)) return;
    releaseFrame();
    limits(m, withinLimits(at));
    m.easeTo({ center:at, offset:[(p.left-p.right)/2, (p.top-p.bottom)/2], duration:240 });
  }, 180);
  return () => clearTimeout(timer);
}

export function frame(bounds: [number, number, number, number], maxZoom = 15, margin = 44) {
  pauseFollow();
  focus((m, animate) => {
    const [w, s, e, n] = bounds;
    limits(m, withinLimits([w,s]) && withinLimits([e,n]));
    const room = Math.min(m.getContainer().clientWidth - cover.left - cover.right, m.getContainer().clientHeight - cover.bottom - cover.top - 64);
    m.fitBounds(bounds, { animate, padding: padding(Math.max(4, Math.min(margin, room / 5))), maxZoom, maxDuration: 1700 });
  });
}

let refining: (() => void) | undefined;
function cancelRefine() { refining?.(); refining = undefined; }
export function fitPlan() {
  cancelRefine();
  const { plan, preview } = usePlan.getState();
  if (!plan || !preview?.points.length) return;
  if (preview.points.length === 1) return flyTo(preview.points[0].at);
  frame(summary(preview.legs).bounds);
  if (preview.pending) {
    const version = focusVersion;
    refining = usePlan.subscribe((s) => {
      if (s.plan?.points !== plan.points || version !== focusVersion) return cancelRefine();
      if (!s.preview?.pending) fitPlan();
    });
  }
}

export function resetNorth() {
  releaseFrame();
  map?.easeTo({ bearing: 0, around: visibleCentre(), duration: 300 });
}

export function zoomBy(delta: number) {
  releaseFrame();
  if (map) map.easeTo({ zoom: map.getZoom() + delta, around: visibleCentre(), duration: 250 });
}

function setPosition(p: { at: LngLat; accuracy: number; time: number } | null) {
  const had = useMap.getState().position != null;
  useMap.setState({ position: p });
  if (had !== (p != null)) applyVisibility();
  const src = map?.getSource('position') as maplibregl.GeoJSONSource | undefined;
  if (!src) return;
  if (!p) return src.setData({ type: 'FeatureCollection', features: [] });
  const r0 = p.accuracy / ((40075016.686 * Math.cos((p.at[1] * Math.PI) / 180)) / 512);
  src.setData({ type: 'FeatureCollection', features: [{ type: 'Feature', properties: { r0, fresh: true }, geometry: { type: 'Point', coordinates: p.at } }] });
}

function pauseFollow() {
  if (useMap.getState().following) useMap.setState({ following: false });
}

let watchVersion = 0;
let expiry: ReturnType<typeof setTimeout> | undefined;
function stopWatch() {
  watchVersion++;
  clearTimeout(expiry);
  releasePosition?.();
  releasePosition = undefined;
}

export function stopLocating() {
  stopWatch();
  useMap.setState({ locating: false, following: false, locationError: null });
  setPosition(null);
}

function startWatch() {
  if (!navigator.geolocation) {
    useMap.setState({ locationError: 'This browser can’t share your location.', locating: false, following: false });
    return;
  }
  const version = ++watchVersion;
  useMap.setState({ locating: true, locationError: null });
  let initial = true;
  try {
    releasePosition = observePosition(
      (pos) => {
        if (version !== watchVersion) return;
        const remaining = 30000 - (Date.now() - pos.timestamp);
        if (!(remaining > 0 && remaining <= 31000) || pos.timestamp < (useMap.getState().position?.time ?? 0)) return;
        const { longitude, latitude, accuracy } = pos.coords;
        if (![longitude, latitude, accuracy].every(Number.isFinite) ||
            Math.abs(longitude) > 180 || Math.abs(latitude) > 90 || accuracy < 0) return;
        clearTimeout(expiry);
        expiry = setTimeout(() => {
          if (version !== watchVersion) return;
          setPosition(null);
          useMap.setState({ locationError: 'No recent position. Waiting for a fresh fix.' });
        }, remaining);
        if (useMap.getState().locationError) useMap.setState({ locationError: null });
        const at: LngLat = [longitude, latitude];
        const { position, following, mpp } = useMap.getState();
        setPosition({ at, accuracy, time: pos.timestamp });
        if (following && (initial || !position)) flyTo(at,14,true);
        // Ignore sub-pixel GPS jitter. Following preserves the user's chosen zoom and heading.
        else if (following && map && !map.isMoving() && distance(at, visibleCentre()) > Math.max(3,mpp*3)) {
          const p = padding(0);
          map.easeTo({ center: at, offset: [(p.left-p.right)/2, (p.top-p.bottom)/2], duration: 320 });
        }
        initial = false;
      },
      (err) => {
        if (version !== watchVersion) return;
        // Unavailable and timeout errors are transient. The same watch can
        // deliver its next position as soon as reception returns.
        if (err.code === 1) {
          stopLocating();
          useMap.setState({ locationError: 'Location is blocked. Allow it in site settings to see your position.' });
        } else if (!useMap.getState().position) {
          useMap.setState({ locationError: 'Waiting for a location fix. Try a clearer view of the sky.' });
        }
      },
    );
  } catch {
    stopLocating();
    useMap.setState({ locationError: 'Can’t access location. Check your browser settings.' });
  }
}

/** A second press while centred turns off the location watch. After a pan it re-centres. */
export function locate() {
  const { position, following } = useMap.getState();
  if (following) return stopLocating();
  useMap.setState({ following: true, locationError: null });
  if (position) flyTo(position.at, 14, true);
  if (!releasePosition) startWatch();
}

document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    stopWatch();
    if (useMap.getState().position) setPosition(null);
  }
  else if (useMap.getState().locating && !releasePosition) startWatch();
});

export function uncoveredBounds(): [number,number,number,number] | undefined {
  if (!map) return;
  const p = padding(0), rect = map.getContainer();
  const points = [p.left,rect.clientWidth-p.right].flatMap((x) =>
    [p.top,rect.clientHeight-p.bottom].map((y) => map!.unproject([x,y])));
  return [Math.min(...points.map(t=>t.lng)),Math.min(...points.map(t=>t.lat)),
    Math.max(...points.map(t=>t.lng)),Math.max(...points.map(t=>t.lat))];
}

export const visibleBounds = () => map?.getBounds().toArray().flat() as [number, number, number, number] | undefined;
export type { Basemap, Overlays };
