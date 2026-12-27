/** NZTM2000 (Krüger series to n³, as in web/src/lib/geo.ts), distances, bearings and Topo50 references. */

/** Degrees. */
export type LngLat = [number, number];
/** NZTM metres, east and north. */
export type EN = [number, number];

const A = 6378137, F = 1 / 298.257222101, LON0 = 173, K0 = 0.9996, FE = 1600000, FN = 10000000;
const n = F / (2 - F), n2 = n * n, n3 = n2 * n;
const SCALE = K0 * (A / (1 + n)) * (1 + n2 / 4 + (n2 * n2) / 64);
const ALPHA = [n / 2 - (2 * n2) / 3 + (5 * n3) / 16, (13 * n2) / 48 - (3 * n3) / 5, (61 * n3) / 240];
const BETA = [n / 2 - (2 * n2) / 3 + (37 * n3) / 96, n2 / 48 + n3 / 15, (17 * n3) / 480];
const DELTA = [2 * n - (2 * n2) / 3 - 2 * n3, (7 * n2) / 3 - (8 * n3) / 5, (56 * n3) / 15];
const RAD = Math.PI / 180;

export function toNztm([lon, lat]: LngLat): EN {
  let dl = lon - LON0;
  if (dl < -180) dl += 360;
  const phi = lat * RAD, lam = dl * RAD, e = (2 * Math.sqrt(n)) / (1 + n);
  const t = Math.sinh(Math.atanh(Math.sin(phi)) - e * Math.atanh(e * Math.sin(phi)));
  // atan2, not atan: with atan the far side of the world, Spain, lands on New Zealand.
  const xi = Math.atan2(t, Math.cos(lam));
  const eta = Math.atanh(Math.sin(lam) / Math.sqrt(1 + t * t));
  let x = eta, y = xi;
  ALPHA.forEach((a, j) => {
    const k = 2 * (j + 1);
    x += a * Math.cos(k * xi) * Math.sinh(k * eta);
    y += a * Math.sin(k * xi) * Math.cosh(k * eta);
  });
  return [FE + SCALE * x, FN + SCALE * y];
}

export function fromNztm([x, y]: EN): LngLat {
  const xi = (y - FN) / SCALE, eta = (x - FE) / SCALE;
  let xi1 = xi, eta1 = eta;
  BETA.forEach((b, j) => {
    const k = 2 * (j + 1);
    xi1 -= b * Math.sin(k * xi) * Math.cosh(k * eta);
    eta1 -= b * Math.cos(k * xi) * Math.sinh(k * eta);
  });
  const chi = Math.asin(Math.sin(xi1) / Math.cosh(eta1));
  let phi = chi;
  DELTA.forEach((d, j) => (phi += d * Math.sin(2 * (j + 1) * chi)));
  const lon = LON0 + Math.atan(Math.sinh(eta1) / Math.cos(xi1)) / RAD;
  return [lon > 180 ? lon - 360 : lon, phi / RAD];
}

/** Metres on the grid, as the walking network measures: within 0.3% of the ground anywhere on the map. */
export const distance = (a: EN, b: EN): number => Math.hypot(b[0] - a[0], b[1] - a[1]);

/** Whether the Topo50 map covers a position. */
export const inside = (e: number, n: number): boolean => e >= 1084000 && e < 2092000 && n > 4722000 && n <= 6234000;

const ROWS = 'ABCDEFGHJKLMNPQRSTUVWXYZ';

/** The Topo50 sheet a position is on, "BQ31", or '' off the map. */
export function sheet(e: number, n: number): string {
  if (!inside(e, n)) return '';
  const column = Math.floor((e - 988000) / 24000), row = Math.floor((6810000 - n) / 36000);
  return ROWS[Math.floor(row / 24)] + ROWS[row % 24] + (column < 10 ? '0' : '') + column;
}

/** "BQ31 487 295": the sheet, then east and north to 100 m, as read off the map's edge. */
export function gridReference(e: number, n: number): string {
  const three = (v: number) => ('00' + Math.floor((v % 100000) / 100)).slice(-3);
  return inside(e, n) ? `${sheet(e, n)} ${three(e)} ${three(n)}` : '';
}
