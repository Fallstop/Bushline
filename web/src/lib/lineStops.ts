import type { LngLat } from './geo.ts';

const RAD = Math.PI / 180;
const METRES = 6371008.8 * RAD;

export type Stop<T> = { place: T; piece: number; along: number; offset: number };

/** One transferable buffer, including an explicit size for each disconnected piece. */
export function packLines(parts: LngLat[][], reverse = false) {
  let n = parts.length;
  for (const part of parts) n += part.length * 2;
  const out = new Float64Array(n);
  let i = 0;
  for (const part of parts) {
    out[i++] = part.length;
    for (let j = 0; j < part.length; j++) {
      const p = part[reverse ? part.length - 1 - j : j];
      out[i++] = p[0]; out[i++] = p[1];
    }
  }
  return out;
}

function delta(d: number) {
  return d > 180 ? d - 360 : d < -180 ? d + 360 : d;
}

function edgeLength(a: Float64Array, i: number) {
  const y = a[i+1] * RAD, v = a[i+3] * RAD;
  const h = Math.sin((v-y)*.5)**2 + Math.cos(y)*Math.cos(v)*Math.sin((a[i+2]-a[i])*RAD*.5)**2;
  return 2*6371008.8*Math.asin(Math.min(1, Math.sqrt(h)));
}

type Hit<T> = { place: T; piece: number; first: number; edge: number; t: number; d2: number };

/**
 * Same projected offset, piece-relative chainage and first-match tie break as shared.geo.LineStops.
 * The worker sorts the points once. It measures only as far as the final stop of each piece.
 */
export class LineStops<T extends { at: LngLat }> {
  private points: T[];

  constructor(places: T[]) {
    this.points = places.slice().sort((a,b) => a.at[1] - b.at[1]);
  }

  private first(south: number) {
    let low = 0, high = this.points.length;
    while (low < high) {
      const mid = (low + high) >>> 1;
      if (this.points[mid].at[1] < south) low = mid + 1;
      else high = mid;
    }
    return low;
  }

  along(a: Float64Array, radius = 400): Stop<T>[] {
    const pad = radius / METRES;
    if (!Number.isFinite(pad) || pad < 0) throw new RangeError('Invalid radius');
    const hits = new Map<T, Hit<T>>();
    for (let piece = 0, pos = 0; pos < a.length; piece++) {
      const n = a[pos++], first = pos;
      pos += n*2;
      if (!Number.isSafeInteger(n) || n < 0 || pos > a.length) throw new RangeError('Invalid piece length');
      for (let start = first; start + 2 < pos; start += 64) {
        const last = Math.min(start + 64, pos - 2);
        let west = a[start], east = west, south = a[start+1], north = south;
        for (let i = start + 2; i <= last; i += 2) {
          west = Math.min(west, a[i]); east = Math.max(east, a[i]);
          south = Math.min(south, a[i+1]); north = Math.max(north, a[i+1]);
        }
        for (let k = this.first(south-pad); k < this.points.length; k++) {
          const place = this.points[k], [lon, lat] = place.at;
          if (lat > north + pad) break;
          const scale = Math.cos(lat * RAD);
          if (east-west <= 180 && (lon < west || lon > east) &&
              Math.min(Math.abs(delta(lon-west)), Math.abs(delta(lon-east)))*scale > pad) continue;
          let best = hits.get(place)?.d2 ?? Infinity, fraction = 0, edge = -1;
          for (let i = start; i < last; i += 2) {
            const x = delta(a[i]-lon)*scale, y = a[i+1]-lat;
            const dx = delta(a[i+2]-a[i])*scale, dy = a[i+3]-a[i+1];
            const l2 = dx*dx + dy*dy;
            const t = l2 ? Math.min(1, Math.max(0, -(x*dx+y*dy)/l2)) : 0;
            const d2 = (x+t*dx)**2 + (y+t*dy)**2;
            if (d2 <= pad*pad && d2 < best) { best = d2; edge = i; fraction = t; }
          }
          if (edge >= 0) hits.set(place, { place, piece, first, edge, t: fraction, d2: best });
        }
      }
    }
    const ordered = [...hits.values()].sort((x,y) => x.edge-y.edge || x.t-y.t || x.d2-y.d2);
    let piece = -1, i = 0, before = 0;
    return ordered.map(hit => {
      if (piece !== hit.piece) { piece = hit.piece; before = 0; i = hit.first; }
      while (i < hit.edge) { before += edgeLength(a, i); i += 2; }
      return { place: hit.place, piece, along: before + hit.t*edgeLength(a, i), offset: Math.sqrt(hit.d2)*METRES };
    });
  }
}
