// Map images and protocols the style needs beyond the tile API.

import * as maplibregl from 'maplibre-gl';
import { type Map as MlMap } from 'maplibre-gl';

/** The campsite tent, as DocSymbols.tent draws it on Android. */
export function addTent(map: MlMap) {
  const d = 2;
  const w = 20 * d, h = 17 * d, inset = 2.4 * d;
  const c = new OffscreenCanvas(w, h);
  const g = c.getContext('2d')!;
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

/**
 * Elevation tiles mark no-data with alpha 0 over the RGB of 0 m; a decoder
 * that premultiplies reads those as -10,000 m and draws cliffs along every
 * gap (docs/tile-api.md). Rewrite them to opaque 0 m before MapLibre sees them.
 */
export function registerDemFill() {
  if (registered) return;
  registered = true;
  maplibregl.addProtocol('demfill', async (params, abort) => {
    const res = await fetch(params.url.replace(/^demfill:\/\//, ''), { signal: abort.signal });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    let img: ImageData;
    if (res.status === 204) {
      // No data anywhere in the tile: all of it is the no-data value.
      img = new ImageData(512, 512);
    } else {
      const bitmap = await createImageBitmap(await res.blob(), { premultiplyAlpha: 'none', colorSpaceConversion: 'none' });
      const c = new OffscreenCanvas(bitmap.width, bitmap.height);
      const g = c.getContext('2d', { willReadFrequently: true })!;
      g.drawImage(bitmap, 0, 0);
      img = g.getImageData(0, 0, c.width, c.height);
    }
    const px = img.data;
    // 0 m in the mapbox encoding: (0 + 10000) / 0.1 = 100000 = 1·65536 + 134·256 + 160.
    for (let i = 0; i < px.length; i += 4) {
      if (px[i + 3] === 0) {
        px[i] = 1; px[i + 1] = 134; px[i + 2] = 160; px[i + 3] = 255;
      }
    }
    return { data: await createImageBitmap(img) };
  });
}
