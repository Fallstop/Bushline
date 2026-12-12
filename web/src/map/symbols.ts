import { heightIsSaved } from './localTiles';
// Map images and protocols the style needs beyond the tile API.

import * as maplibregl from 'maplibre-gl';
import { type Map as MlMap } from 'maplibre-gl';
import { docTile } from '../lib/data';
import { DOC_SCHEME, tileAddress } from './docScheme';

/** The campsite tent, as DocSymbols.tent draws it on Android. */
export function addTent(map: MlMap) {
  const d = 2;
  const w = 20 * d, h = 17 * d, inset = 2.4 * d;
  const c = new OffscreenCanvas(w, h);
  // Read back once below: a software canvas saves spinning up (and reading from) a GPU one.
  const g = c.getContext('2d', { willReadFrequently: true })!;
  const outline = new Path2D(`M${w / 2} ${inset}L${w - inset} ${h - inset}L${inset} ${h - inset}Z`);
  const door = new Path2D(`M${w / 2 - 2.6 * d} ${h - inset}L${w / 2} ${h - inset - 5.2 * d}L${w / 2 + 2.6 * d} ${h - inset}Z`);
  g.lineJoin = 'round';
  g.lineCap = 'round';
  g.strokeStyle = '#fff';
  g.lineWidth = 4.4 * d;
  g.stroke(outline);
  g.fillStyle = '#fff';
  g.fill(outline);
  g.strokeStyle = '#2a211b';
  g.lineWidth = 1.8 * d;
  g.stroke(outline);
  g.fillStyle = '#2a211b';
  g.fill(door);
  map.addImage('doc-tent', g.getImageData(0, 0, w, h), { pixelRatio: d });
}

let registered = false;

/** Pass just the requested vector tile from the search worker to MapLibre. */
export function registerDocTiles() {
  maplibregl.addProtocol(DOC_SCHEME, async (params, abort) => {
    abort.signal.throwIfAborted();
    const data = await docTile(...tileAddress(params.url));
    abort.signal.throwIfAborted();
    return { data };
  });
}

/**
 * Elevation tiles mark no-data with alpha 0 over the RGB of 0 m; a decoder
 * that premultiplies reads those as -10,000 m and draws cliffs along every
 * gap (docs/tile-api.md). Rewrite them to opaque 0 m before MapLibre sees them,
 * in dem.worker.ts: decoding and reading back every tile is too much for the page's thread.
 */
export function registerDemFill() {
  if (registered) return;
  registered = true;
  // Made on first use: the vector Topo basemap draws no relief, so most visits never need them.
  let workers: Worker[] | undefined;
  const waiting = new Map<number, { resolve: (b: ImageBitmap) => void; reject: (e: Error) => void }>();
  let next = 0;
  const start = () =>
    [0, 1].map(() => {
      const w = new Worker(new URL('./dem.worker.ts', import.meta.url), { type: 'module' });
      w.onmessage = (e: MessageEvent<{ id: number; data?: ImageBitmap; error?: string }>) => {
        const p = waiting.get(e.data.id);
        waiting.delete(e.data.id);
        if (e.data.data) p?.resolve(e.data.data);
        else p?.reject(new Error(e.data.error));
      };
      return w;
    });
  maplibregl.addProtocol('demfill', (params, abort) => {
    const id = ++next;
    workers ??= start();
    const w = workers[id % workers.length];
    return new Promise<{ data: ImageBitmap }>((resolve, reject) => {
      waiting.set(id, { resolve: (data) => resolve({ data }), reject });
      abort.signal.addEventListener('abort', () => {
        if (!waiting.delete(id)) return;
        w.postMessage({ id, abort: true });
        reject(new DOMException('Aborted', 'AbortError'));
      });
      const url = new URL(params.url.replace(/^demfill:\/\//, ''), location.href).href;
      w.postMessage({ id, url, saved: heightIsSaved(url) });
    });
  });
}
