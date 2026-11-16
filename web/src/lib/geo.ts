// Small geodesy for the UI: NZTM2000 (port of toporender's proj.rs, Krüger
// series to n³), distances, compass points and coordinate parsing.

export type LngLat = [number, number];

const A = 6378137, F = 1 / 298.257222101, LON0 = 173, K0 = 0.9996, FE = 1600000, FN = 10000000;
const n = F / (2 - F), n2 = n * n, n3 = n2 * n;
const bigA = (A / (1 + n)) * (1 + n2 / 4 + (n2 * n2) / 64);
const alpha = [n / 2 - (2 * n2) / 3 + (5 * n3) / 16, (13 * n2) / 48 - (3 * n3) / 5, (61 * n3) / 240];
const beta = [n / 2 - (2 * n2) / 3 + (37 * n3) / 96, n2 / 48 + n3 / 15, (17 * n3) / 480];
const delta = [2 * n - (2 * n2) / 3 - 2 * n3, (7 * n2) / 3 - (8 * n3) / 5, (56 * n3) / 15];
const rad = Math.PI / 180;

/** Longitude, latitude (degrees) to NZTM easting, northing (metres). */
export function toNztm([lon, lat]: LngLat): [number, number] {
  let dl = lon - LON0;
  if (dl < -180) dl += 360;
  const phi = lat * rad, lam = dl * rad;
  const e = (2 * Math.sqrt(n)) / (1 + n);
  const t = Math.sinh(Math.atanh(Math.sin(phi)) - e * Math.atanh(e * Math.sin(phi)));
  const xi = Math.atan(t / Math.cos(lam));
  const eta = Math.atanh(Math.sin(lam) / Math.sqrt(1 + t * t));
  let x = eta, y = xi;
  alpha.forEach((a, j) => {
    const k = 2 * (j + 1);
    x += a * Math.cos(k * xi) * Math.sinh(k * eta);
    y += a * Math.sin(k * xi) * Math.cosh(k * eta);
  });
  return [FE + K0 * bigA * x, FN + K0 * bigA * y];
}

/** NZTM easting, northing to longitude, latitude. */
export function fromNztm([x, y]: [number, number]): LngLat {
  const xi = (y - FN) / (K0 * bigA), eta = (x - FE) / (K0 * bigA);
  let xi1 = xi, eta1 = eta;
  beta.forEach((b, j) => {
    const k = 2 * (j + 1);
    xi1 -= b * Math.sin(k * xi) * Math.cosh(k * eta);
    eta1 -= b * Math.cos(k * xi) * Math.sinh(k * eta);
  });
  const chi = Math.asin(Math.sin(xi1) / Math.cosh(eta1));
  let phi = chi;
  delta.forEach((d, j) => (phi += d * Math.sin(2 * (j + 1) * chi)));
  const lon = LON0 + Math.atan(Math.sinh(eta1) / Math.cos(xi1)) / rad;
  return [lon > 180 ? lon - 360 : lon, phi / rad];
}

/** Great-circle distance in metres. */
export function distance(a: LngLat, b: LngLat): number {
  const [p1, p2] = [a[1] * rad, b[1] * rad];
  const h = Math.sin((p2 - p1) / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(((b[0] - a[0]) * rad) / 2) ** 2;
  return 2 * 6371008.8 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** Initial bearing from a to b, degrees clockwise from true north. */
export function bearing(a: LngLat, b: LngLat): number {
  const [p1, p2, dl] = [a[1] * rad, b[1] * rad, (b[0] - a[0]) * rad];
  const t = Math.atan2(Math.sin(dl) * Math.cos(p2), Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl));
  return (t / rad + 360) % 360;
}

const POINTS = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'];
export const compassPoint = (deg: number) => POINTS[Math.round(deg / 45) % 8];

export function formatDistance(m: number): string {
  if (m < 1000) return `${Math.round(m / 10) * 10} m`;
  if (m < 10000) return `${(m / 1000).toFixed(1)} km`;
  return `${Math.round(m / 1000)} km`;
}

/** "1.2 km NE" from a to b. */
export const fromHere = (a: LngLat, b: LngLat) => `${formatDistance(distance(a, b))} ${compassPoint(bearing(a, b))}`;

export const formatNztm = ([x, y]: [number, number]) => `${Math.round(x)} E ${Math.round(y)} N`;
export const formatLatLon = ([lon, lat]: LngLat) => `${Math.abs(lat).toFixed(5)}° ${lat < 0 ? 'S' : 'N'}, ${Math.abs(lon).toFixed(5)}° ${lon < 0 ? 'W' : 'E'}`;

const inNz = ([lon, lat]: LngLat) => lat > -53 && lat < -28 && ((lon > 160 && lon <= 180) || (lon >= -180 && lon < -170));

/**
 * Coordinates as people paste them: "-41.29, 174.78", "41.29 S 174.78 E",
 * "174.78 -41.29", or an NZTM pair "1748735 5427916". Null when it is not one.
 */
export function parseCoordinates(text: string): LngLat | null {
  const s = text.trim().replace(/[°,;]/g, ' ');
  const hemi = s.match(/^(-?\d+(?:\.\d+)?)\s*([NS])\s+(-?\d+(?:\.\d+)?)\s*([EW])$/i);
  if (hemi) {
    const lat = parseFloat(hemi[1]) * (/s/i.test(hemi[2]) ? -1 : 1);
    const lon = parseFloat(hemi[3]) * (/w/i.test(hemi[4]) ? -1 : 1);
    return inNz([lon, lat]) ? [lon, lat] : null;
  }
  const nums = s.split(/\s+/).filter(Boolean);
  if (nums.length !== 2 || nums.some((v) => !/^-?\d+(\.\d+)?$/.test(v))) return null;
  const [a, b] = nums.map(Number);
  if (Math.abs(a) > 100000 && Math.abs(b) > 100000) {
    const [e, nn] = a < b ? [a, b] : [b, a];
    const ll = fromNztm([e, nn]);
    return inNz(ll) ? ll : null;
  }
  for (const ll of [[b, a], [a, b]] as LngLat[]) if (inNz(ll)) return ll;
  return null;
}

/** Fold case and macrons, so "taupo" finds "Taupō". */
export const fold = (s: string) => s.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();
