// Main-thread side of data.worker.ts.

import type { Record } from './api';
import type { LngLat } from './geo';
import { packLines } from './lineStops';
import type { WalkDetail, WalkReference } from './guide';
import type { DatasetInfo, DocDetail, DocKind, RouteStop, SearchHit } from './types';

type Listener = {
  /** The worker can now cut tiles for this overlay. */
  layer?: (kind: DocKind) => void;
  dataset?: (info: DatasetInfo) => void;
  error?: (id: string, message: string) => void;
  lost?: (message: string) => void;
};

let worker: Worker | undefined;
const waiting = new Map<number, (m: { value?: unknown; error?: string }) => void>();
let next = 1;
let listener: Listener = {};

function lost(message: string) {
  worker?.terminate();
  worker = undefined;
  for (const reply of waiting.values()) reply({ error:message });
  waiting.clear();
  listener.lost?.(message);
}

function openWorker() {
  const w = new Worker(new URL('./data.worker.ts', import.meta.url), { type:'module' });
  w.onmessage = receive;
  w.onerror = e => {
    e.preventDefault();
    if (w === worker) lost(e.message || 'Map data worker stopped');
  };
  w.onmessageerror = () => { if (w === worker) lost('Cannot read the map data response'); };
  return w;
}

function receive(e: MessageEvent) {
  if (e.currentTarget !== worker) return;
  const m = e.data;
  if (m.type === 'reply') {
    waiting.get(m.id)?.(m);
    waiting.delete(m.id);
  } else if (m.type === 'layer') listener.layer?.(m.kind);
  else if (m.type === 'dataset') listener.dataset?.(m.info);
  else if (m.type === 'error') {
    if (m.dataset) listener.error?.(m.dataset, m.error);
    else lost(m.error);
  }
}

// Start in parallel with the release. If startup fails, the normal load path
// handles the error and lets the user retry without leaving an active trip.
try { worker = openWorker(); } catch { /* retry on load */ }

function ask<T>(msg: object, transfer: Transferable[] = []): Promise<T> {
  const id = next++;
  return new Promise((resolve, reject) => {
    if (!worker) return reject(Error('Map data unavailable'));
    waiting.set(id, (m) => (m.error ? reject(new Error(m.error)) : resolve(m.value as T)));
    try { worker.postMessage({ ...msg, id }, transfer); }
    catch (error) { waiting.delete(id); reject(error); }
  });
}

export function loadData(records: { doc?: Record; places?: Record; guide?: Record }, on: Listener) {
  listener = on;
  try {
    if (!worker) {
      worker = openWorker();
      if (placesWanted) worker.postMessage({ type:'places' });
      if (guideWanted) worker.postMessage({ type:'guide' });
    }
    worker.postMessage({ type: 'load', ...records });
  } catch (error) { lost(String(error)); }
}

let held: (() => void) | undefined;
/** Whoever is holding the load back gives `go`, which lets it start (see `wantData`). */
export function whenWanted(go: () => void) {
  if (placesWanted || guideWanted) go();
  else held = go;
}

let placesWanted = false;
/** Let the place names download (after DOC); until then they wait. */
export function wantPlaces() {
  if (placesWanted) return;
  placesWanted = true;
  worker?.postMessage({ type: 'places' });
}

let guideWanted = false;
/** Let the DOC guide download (after DOC); until then it waits. */
export function wantGuide() {
  if (guideWanted) return;
  guideWanted = true;
  held?.();
  held = undefined;
  worker?.postMessage({ type: 'guide' });
}

/** Something (a search) needs the data now: a load being held back starts, place names and the guide included. */
export function wantData() {
  held?.();
  held = undefined;
  wantPlaces();
  wantGuide();
}

/**
 * Live DOC alerts: asked for once the guide is in (by the worker), then whenever the page comes
 * back into view, the network returns, or every 15 minutes while it is in view; the worker keeps
 * to at most one answered request per 15 minutes.
 */
export function watchLiveAlerts() {
  const ask = () => document.visibilityState === 'visible' && worker?.postMessage({ type: 'live' });
  document.addEventListener('visibilitychange', ask);
  window.addEventListener('online', ask);
  setInterval(ask, 15 * 60 * 1000);
}

export function docTile(kind: DocKind, z: number, x: number, y: number) {
  return ask<ArrayBuffer>({ type: 'tile', kind, z, x, y });
}

export function routeStops(lines: LngLat[][], reverse = false) {
  const packed = packLines(lines, reverse);
  return ask<RouteStop[]>({ type: 'stops', packed }, [packed.buffer]);
}

export const search = (q: string, from: LngLat, pointsOnly = false, docId?: string) => ask<{ doc: SearchHit[]; places: SearchHit[] }>({ type: 'search', q, from, pointsOnly, docId });
export const docDetail = (featureId: string) => ask<DocDetail | null>({ type: 'detail', featureId });
export const walkReference = (walkId: string) => ask<WalkReference | null>({ type: 'reference', walkId });
export const walkDetail = (walkId: string) => ask<WalkDetail | null>({ type: 'walk', walkId });
export const nearby = (at: LngLat, radius = 5000, limit = 6) => ask<SearchHit[]>({ type: 'near', at, radius, limit });
