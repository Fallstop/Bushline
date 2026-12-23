import { MercatorCoordinate, type Map as MlMap } from 'maplibre-gl';

/**
 * MapLibre's camera as an affine map from Web Mercator world units to
 * drawing-buffer pixels. Exact without pitch, which the map never has.
 */
export function cameraAffine(map: MlMap, scale: number): Float64Array {
  const c = MercatorCoordinate.fromLngLat(map.getCenter());
  const eps = 1024 / (512 * 2 ** map.getZoom());
  const at = (x: number, y: number) => map.project(new MercatorCoordinate(x, y).toLngLat());
  const p0 = at(c.x, c.y), px = at(c.x + eps, c.y), py = at(c.x, c.y + eps);
  const a0 = ((px.x - p0.x) / eps) * scale, a1 = ((py.x - p0.x) / eps) * scale;
  const a3 = ((px.y - p0.y) / eps) * scale, a4 = ((py.y - p0.y) / eps) * scale;
  return new Float64Array([a0, a1, p0.x * scale - a0 * c.x - a1 * c.y, a3, a4, p0.y * scale - a3 * c.x - a4 * c.y]);
}
