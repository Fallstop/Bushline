// MapLibre's own worker, which cuts every tile but vector Topo's.

import { clearPrewarmedResources, getGlobalDispatcher, prewarm, setWorkerUrl } from 'maplibre-gl';
// Bundle the standard MapLibre worker under a content-addressed URL for offline use.
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url';

setWorkerUrl(workerUrl);

// A worker whose script did not arrive says so once, perhaps before there is a map to hear it, and then
// answers nothing. When the script is to be had, MapLibre starts another and the map's style again.
getGlobalDispatcher().once('error', async () => {
  const arrives = () => fetch(workerUrl).then(async (r) => r.ok && !!(await r.blob())).catch(() => false);
  for (let wait = 1000; !(await arrives()); wait = Math.min(2 * wait, 30000)) await new Promise((go) => setTimeout(go, wait));
  void getGlobalDispatcher().ensureWorkers();
});

let early = false;

/** Fetch what MapLibre needs to draw the opening view while the app draws itself, not once the map is made. */
export function startMapWorker() {
  early = true;
  prewarm();
  // The letters of the labels, which it would ask for only on reading a tile.
  fetch('/glyphs/Noto Sans Medium/0-255.pbf').catch(() => {});
}

/** Before another attempt at the map: the script may have failed with the rest. */
export function dropMapWorker() {
  if (early) clearPrewarmedResources();
  early = false;
}
