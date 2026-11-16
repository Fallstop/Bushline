// Bushline tile API v1 (docs/tile-api.md), read from this site's own origin:
// the Worker (and Vite in development) forwards /v1 to the tile server.

export interface Record { id: string; url: string; sha256: string; bytes: number }
export interface Release { schemaVersion: 1; release: string; published: string; layers: Record[]; datasets?: Record[] }

export interface Source {
  id: string;
  title: string;
  licensors: string[];
  producers: string[];
  licence: string;
  licenceUrl: string;
  captureStart?: string;
  captureEnd?: string;
}

export interface LayerJson {
  tilejson: string;
  name: string;
  tiles: string[];
  minzoom: number;
  maxzoom: number;
  bounds: [number, number, number, number];
  attribution: string;
  bushline: {
    kind: 'raster' | 'vector';
    format: string;
    tileSize: number;
    cellZoom: number;
    overview?: { minzoom: number; maxzoom: number };
    schema?: { name: string; version: string };
    dem?: { encoding: string; baseShift: number; interval: number; nodata: string };
    sources: Source[];
    cells?: { url: string; sha256: string; bytes: number; count: number };
  };
}

export interface Cell { x: number; y: number; minzoom: number; maxzoom: number; sourceIds: string[] }

export interface DatasetFile { id: string; url: string; sha256: string; bytes: number; content: { sha256: string; bytes: number }; features: number }
export interface Dataset { id: string; name: string; snapshotDate: string; attribution: string; files: DatasetFile[]; sources: Source[] }

async function sha256(bytes: ArrayBuffer): Promise<string> {
  const d = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
  return Array.from(d, (b) => b.toString(16).padStart(2, '0')).join('');
}

/** What index.html started fetching before the app loaded (absent in workers). */
interface Boot { release: Release; bodies: Map<string, Promise<ArrayBuffer | null>> }
const boot = (globalThis as { __boot?: Promise<Boot> }).__boot?.catch(() => null);

async function early(url: string): Promise<ArrayBuffer | null> {
  const b = await boot;
  const body = b?.bodies.get(url);
  b?.bodies.delete(url);
  return (await body) ?? null;
}

/** Fetch bytes and check them against the size and SHA-256 the release advertised. */
export async function verified(url: string, sha: string, bytes: number, init?: RequestInit): Promise<ArrayBuffer> {
  let body = await early(url);
  if (!body) {
    const res = await fetch(url, init);
    if (!res.ok) throw new Error(`${url}: HTTP ${res.status}`);
    body = await res.arrayBuffer();
  }
  if (body.byteLength !== bytes || (await sha256(body)) !== sha) throw new Error(`${url} does not match its release record`);
  return body;
}

const json = <T>(buf: ArrayBuffer): T => JSON.parse(new TextDecoder().decode(buf)) as T;

export async function release(): Promise<Release> {
  // An early fetch that failed is simply made again here.
  const b = await boot;
  if (b) return b.release;
  const res = await fetch('/v1/release', { cache: 'no-cache' });
  if (!res.ok) throw new Error(`release: HTTP ${res.status}`);
  return res.json();
}

export const layer = (r: Record) => verified(r.url, r.sha256, r.bytes).then(json<LayerJson>);
export const dataset = (r: Record) => verified(r.url, r.sha256, r.bytes).then(json<Dataset>);
export const cells = (l: LayerJson) =>
  l.bushline.cells ? verified(l.bushline.cells.url, l.bushline.cells.sha256, l.bushline.cells.bytes).then((b) => json<{ cellZoom: number; cells: Cell[] }>(b)) : null;

/** A dataset file: verified as stored, gunzipped, verified again, parsed. */
export async function datasetFile<T>(f: DatasetFile): Promise<T> {
  const gz = await verified(f.url, f.sha256, f.bytes);
  const plain = await new Response(new Blob([gz]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer();
  if (plain.byteLength !== f.content.bytes || (await sha256(plain)) !== f.content.sha256) throw new Error(`${f.id}: content does not match`);
  return json<T>(plain);
}
