// What the UI and the map's own modules know about the map: its state as a store, and where it opens.

import { create } from 'zustand';
import type * as api from '../lib/api';
import type { LngLat } from '../lib/geo';
import type { DatasetInfo } from '../lib/types';
import { useApp } from '../state/store';
import { OVERVIEW_MAX_UPP } from './topoBoot';
import type { TopoInfo, TopoStatus } from './topoLayer';

export const CAMERA_KEY = 'bushline-camera';

export const references = ['doc', 'places', 'doc-guide'] as const;
export type Reference = typeof references[number];
export type Availability = 'loading' | 'ready' | 'failed' | 'absent';

/** What the UI shows about the map and its data. */
interface MapState {
  ready: boolean;
  error: string | null;
  release: api.Release | null;
  layers: Map<string, api.LayerJson>;
  datasets: DatasetInfo[];
  availability: Record<Reference, Availability>;
  topo: TopoInfo | null;
  topoError: string | null;
  /** What vector Topo is doing (see `TopoStatus`); null until it starts. */
  topoStatus: TopoStatus | null;
  zoom: number;
  bearing: number;
  centre: LngLat;
  /** Metres per CSS pixel at the centre. */
  mpp: number;
  position: { at: LngLat; accuracy: number; time: number } | null;
  locating: boolean;
  following: boolean;
  locationError: string | null;
}

export const useMap = create<MapState>(() => ({
  ready: false,
  error: null,
  release: null,
  layers: new Map(),
  datasets: [],
  availability: { doc: 'loading', places: 'loading', 'doc-guide': 'loading' },
  topo: null,
  topoError: null,
  topoStatus: null,
  zoom: 5,
  bearing: 0,
  centre: [172.5, -41],
  mpp: 1000,
  position: null,
  locating: false,
  following: false,
  locationError: null,
}));

export function savedCamera(): { center: LngLat; zoom: number; bearing: number } | null {
  try {
    const c = JSON.parse(localStorage.getItem(CAMERA_KEY) ?? 'null');
    return c && Array.isArray(c.center) && c.center.length === 2 && c.center.every(Number.isFinite) &&
      Math.abs(c.center[0]) <= 180 && Math.abs(c.center[1]) <= 85.06 && Number.isFinite(c.zoom) && Number.isFinite(c.bearing) ? c : null;
  } catch {
    return null;
  }
}

/** The camera the map opens at: from the link, else the saved one, else none (the whole country). */
export function startCamera() {
  const hash = location.hash.match(/map=([\d.]+)\/(-?[\d.]+)\/(-?[\d.]+)/);
  return hash && Number.isFinite(+hash[1]) && Math.abs(+hash[2]) <= 85.06 && Math.abs(+hash[3]) <= 180 ? { zoom: +hash[1], center: [+hash[3], +hash[2]] as LngLat } : savedCamera();
}

/** Metres per CSS pixel the map opens at. */
export function startMpp() {
  const start = startCamera();
  return start ? (40075016.686 * Math.cos((start.center[1] * Math.PI) / 180)) / (512 * 2 ** start.zoom) : 1e6;
}

/**
 * Ground metres per device pixel past which vector Topo stops, before the layer has started and can
 * say exactly: Topo250's limit. (Were no Topo250 published, wider views than Topo50 draws would
 * open on vector Topo's bare sea until the layer said so.)
 */
const VECTOR_WIDEST_UPP = OVERVIEW_MAX_UPP;

/**
 * Whether vector Topo is what the map shows. There is no raster under it: where it cannot draw
 * (zoomed out past its coarsest level, off the pack, or failed) the map is OSM, and says so.
 */
export function vectorDraws(mpp = useMap.getState().mpp): boolean {
  const { topoStatus: s, topoError } = useMap.getState();
  if (topoError || (s?.tiles.unavailable && !s.tiles.shown)) return false;
  if (s && s.state !== 'starting') return s.state !== 'too-wide' && s.state !== 'outside' && s.state !== 'failed';
  // Before the layer has started: the same camera test, from the zoom.
  return mpp / (window.devicePixelRatio || 1) <= (s?.widestUpp ?? VECTOR_WIDEST_UPP);
}

/** Whether the map opens on a view vector Topo draws. */
export const opensOnVector = () => useApp.getState().basemap === 'topo' && vectorDraws(startMpp());
