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

const latLon = (lat: number, lon: number): LngLat | null =>
  Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && (lat || lon) ? [lon, lat] : null;

function degrees(raw: string, side?: string): number {
  const t = raw.replace(/[′’]/g, "'").replace(/[″”]/g, '"').replace(/°/g, '° ').replace(/'/g, "' ").trim();
  const m = /^([+-]?\d{1,3}(?:\.\d+)?)(?:\s*°)?(?:\s+(\d{1,2}(?:\.\d+)?)(?:\s*')?(?:\s+(\d{1,2}(?:\.\d+)?)\s*"?)?)?$/.exec(t);
  if (!m || (m[2] && m[1].includes('.')) || (m[3] && m[2].includes('.'))) return NaN;
  const min = Number(m[2] || 0), sec = Number(m[3] || 0), negative = side === 'S' || side === 'W';
  if (min >= 60 || sec >= 60 || (side && ((m[1][0] === '-' && !negative) || (m[1][0] === '+' && negative)))) return NaN;
  return (Math.abs(+m[1]) + min/60 + sec/3600) * (negative || m[1][0] === '-' ? -1 : 1);
}

/** Same paste formats as CoordinateInput on Android. Don't guess from numbers in a place name. */
export function parseCoordinates(text: string): LngLat | null {
  if (!text || text.length > 2048 || !/\d/.test(text)) return null;
  const s = text.toUpperCase().trim().replace(/−/g, '-').replace(/º/g, '°').replace(/\s+/g, ' ');
  if (/^(GEO:|HTTPS?:\/\/)/.test(s)) {
    const url = s.replaceAll('%2C', ',').replaceAll('%20', ' ');
    const pair = /(?:[?&](?:Q|QUERY|LL)=|\/@|#MAP=\d+(?:\.\d+)?\/|[?&]MLAT=)([+-]?\d{1,3}(?:\.\d+)?)(?:,|\/|&MLON=)\s*([+-]?\d{1,3}(?:\.\d+)?)(?=[,&#/()]|$)/.exec(url);
    if (pair) return latLon(+pair[1], +pair[2]);
    if (!url.startsWith('GEO:')) return null;
    const fields = url.slice(4).split(/[?;]/)[0].split(',').map(v => v.trim());
    return fields.length >= 2 && fields.length <= 3 && fields.every(v => /^[+-]?\d+(?:\.\d+)?$/.test(v)) ?
      latLon(+fields[0], +fields[1]) : null;
  }
  const grid = /^(?:NZTM(?:2000)?\s*)?([EN]?)\s*(\d{7}(?:\.\d+)?)\s*([EN]?)\s*[,; ]\s*([EN]?)\s*(\d{7}(?:\.\d+)?)\s*([EN]?)$/.exec(s);
  if (grid) {
    const first = +grid[2], second = +grid[5], eastFirst = first < second;
    const a = grid[1]+grid[3], b = grid[4]+grid[6];
    if ((a && a !== (eastFirst ? 'E' : 'N')) || (b && b !== (eastFirst ? 'N' : 'E'))) return null;
    const e = Math.min(first, second), n = Math.max(first, second);
    return e >= 1000000 && e <= 2200000 && n >= 4700000 && n <= 6300000 ? fromNztm([e, n]) : null;
  }
  const pair = /^([+-]?\d{1,3}(?:\.\d+)?)°?\s*[,; ]\s*([+-]?\d{1,3}(?:\.\d+)?)°?$/.exec(s);
  if (pair) {
    const a = +pair[1], b = +pair[2];
    return Math.abs(a) >= 160 && b >= -55 && b <= -28 ? latLon(b, a) : latLon(a, b);
  }
  const labels = [...s.matchAll(/[NSEW]/g)];
  if (!labels.length && s.includes('°') && s.split(',').length === 2) {
    const [a, b] = s.split(',');
    return latLon(degrees(a), degrees(b));
  }
  if (labels.length !== 2) return null;
  const [first, second] = labels;
  const a = first.index!, b = second.index!, latFirst = /[NS]/.test(first[0]);
  if (latFirst === /[NS]/.test(second[0]) || (a !== 0 && b !== s.length - 1)) return null;
  const x = degrees(a === 0 ? s.slice(1,b).replace(/[,; ]+$/, '') : s.slice(0,a), first[0]);
  const y = degrees(a === 0 ? s.slice(b+1) : s.slice(a+1,b).replace(/^[,; ]+/, ''), second[0]);
  return latFirst ? latLon(x, y) : latLon(y, x);
}

// One form for words that the Topo map, the Gazetteer and DOC shorten differently. "St" may also be a
// street, or the start of "Stewart" while that is typed. So a saint's key has both forms.
const FORMS: { [word: string]: string } = { mt: 'mount', mts: 'mountains', tk: 'track', tks: 'tracks', stm: 'stream', st: 'st saint', saint: 'st saint' };
const SHORTENED = /(^| )(mts?|tks?|stm|st(?= )|saint|biv[^ ]*)(?= |$)/g;

/** The app's `searchKey`. Fold case, macrons and shortened words, so "taupo" finds "Taupō" and "Mt Cook" "Mount Cook". Never fold a key. */
export const fold = (s: string) => (/^[a-z\d]+(?: [a-z\d]+)*$/i.test(s) ? s.toLowerCase()
  : s.normalize('NFD').replace(/[\p{M}'’ʻ]/gu, '').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim())
  .replace(SHORTENED, (_, before, word) => before + (FORMS[word] ?? 'biv'));
