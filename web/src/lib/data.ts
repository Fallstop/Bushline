// Main-thread side of data.worker.ts.

import type { Record } from './api';
import type { LngLat } from './geo';
import type { WalkDetail } from './guide';
import type { DatasetInfo, DocDetail, DocKind, SearchHit } from './types';

type Listener = {
  /** A slim FeatureCollection for the map, as JSON. */
  layer?: (kind: DocKind, data: Blob) => void;
  dataset?: (info: DatasetInfo) => void;
  error?: (message: string) => void;
  loaded?: () => void;
};

const worker = new Worker(new URL('./data.worker.ts', import.meta.url), { type: 'module' });
const waiting = new Map<number, (m: { value?: unknown; error?: string }) => void>();
let next = 1;
let listener: Listener = {};

worker.onmessage = (e: MessageEvent) => {
  const m = e.data;
  if (m.type === 'reply') {
    waiting.get(m.id)?.(m);
    waiting.delete(m.id);
  } else if (m.type === 'layer') listener.layer?.(m.kind, m.data);
  else if (m.type === 'dataset') listener.dataset?.(m.info);
  else if (m.type === 'error') listener.error?.(m.error);
  else if (m.type === 'loaded') listener.loaded?.();
};

function ask<T>(msg: object): Promise<T> {
  const id = next++;
  return new Promise((resolve, reject) => {
    waiting.set(id, (m) => (m.error ? reject(new Error(m.error)) : resolve(m.value as T)));
    worker.postMessage({ ...msg, id });
  });
}

export function loadData(records: { doc?: Record; places?: Record; guide?: Record }, on: Listener) {
  listener = on;
  worker.postMessage({ type: 'load', ...records });
}

let held: (() => void) | undefined;
/** Whoever is holding the load back gives `go`, which lets it start (see `wantData`). */
export function whenWanted(go: () => void) {
  held = go;
}

let placesWanted = false;
/** Let the place names download (after DOC); until then they wait. */
export function wantPlaces() {
  if (placesWanted) return;
  placesWanted = true;
  worker.postMessage({ type: 'places' });
}

let guideWanted = false;
/** Let the DOC guide download (after DOC); until then it waits. */
export function wantGuide() {
  if (guideWanted) return;
  guideWanted = true;
  worker.postMessage({ type: 'guide' });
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
  const ask = () => document.visibilityState === 'visible' && worker.postMessage({ type: 'live' });
  document.addEventListener('visibilitychange', ask);
  window.addEventListener('online', ask);
  setInterval(ask, 15 * 60 * 1000);
}

export const search = (q: string, from: LngLat) => ask<{ doc: SearchHit[]; places: SearchHit[] }>({ type: 'search', q, from });
export const docDetail = (featureId: string) => ask<DocDetail | null>({ type: 'detail', featureId });
export const walkDetail = (walkId: string) => ask<WalkDetail | null>({ type: 'walk', walkId });
export const nearby = (at: LngLat, radius = 5000, limit = 6) => ask<SearchHit[]>({ type: 'near', at, radius, limit });
