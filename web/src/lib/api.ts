// Bushline tile API v1 (docs/tile-api.md), read from this site's own origin:
// the Worker (and Vite in development) forwards /v1 to the tile server.

import { load as loadDecoder, unpack } from '../topo/pkg/topo_unpack.js';
import { readFeatures } from './features.ts';
import { runsTopo } from './simd.ts';

export interface Record { id: string; url: string; sha256: string; bytes: number }
export interface Release { schemaVersion: 1; release: string; published: string; layers: Record[]; datasets?: Record[] }

export interface Source {
  id: string;
  title: string;
  licensors: string[];
  producers: string[];
  licence: string;
  licenceUrl: string;
  verticalDatum?: string;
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
    overview?: { minzoom: number; maxzoom: number; sha256?: string; bytes?: number };
    schema?: { name: string; version: string };
    dem?: { encoding: string; baseShift: number; interval: number; nodata: string };
    sources: Source[];
    cells?: { url: string; sha256: string; bytes: number; count: number };
  };
}

export interface Cell { x: number; y: number; sha256?: string; bytes?: number; minzoom: number; maxzoom: number; sourceIds: string[] }

export interface DatasetFile { id: string; url: string; sha256: string; bytes: number; content: { sha256: string; bytes: number }; features: number }
export interface Dataset { id: string; name: string; snapshotDate: string; attribution: string; files: DatasetFile[]; sources: Source[] }

export async function sha256(bytes: ArrayBuffer | Uint8Array<ArrayBuffer>): Promise<string> {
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

let triedBoot = false;

export async function release(): Promise<Release> {
  // Discard the early result on retry, even if it was JSON with an invalid schema.
  const b = triedBoot ? null : await boot;
  triedBoot = true;
  if (b) return b.release;
  const res = await fetch('/v1/release', { cache: 'no-cache' });
  if (!res.ok) throw new Error(`release: HTTP ${res.status}`);
  return res.json();
}

export const layer = (r: Record) => verified(r.url, r.sha256, r.bytes).then(json<LayerJson>);
export const dataset = (r: Record) => verified(r.url, r.sha256, r.bytes, { signal: AbortSignal.timeout(20000) }).then(json<Dataset>);
export const cells = (l: LayerJson) =>
  l.bushline.cells ? verified(l.bushline.cells.url, l.bushline.cells.sha256, l.bushline.cells.bytes, { signal: AbortSignal.timeout(12000) }).then((b) => json<{ cellZoom: number; cells: Cell[] }>(b)) : null;

/** Frees a buffer that is done with. Left to the garbage collector, tens of megabytes of them outlive the start of a visit. */
export function free(buffer: ArrayBuffer & { transfer?(length: number): ArrayBuffer }) { buffer.transfer?.(0); }

/** Where a server that packs a dataset's files smaller has one: named by its content, all that the record says of it. */
export const zstdUrl = (f: DatasetFile) => `/v1/o/${f.content.sha256}.geojson.zst`;

/** The decoder needs what the renderer does. A browser without it keeps to gzip. */
export const readsZstd = runsTopo;

async function checked(f: DatasetFile, plain: ArrayBuffer): Promise<ArrayBuffer> {
  if (plain.byteLength !== f.content.bytes || (await sha256(plain)) !== f.content.sha256) throw new Error(`${f.id}: content does not match`);
  return plain;
}

/** What a file from `zstdUrl` holds, which is all that says whether it is the right one. */
export const fromZstd = async (f: DatasetFile, frame: ArrayBuffer) => checked(f, await unpack(new Uint8Array(frame), f.content.bytes));

async function fromGzip(f: DatasetFile, init?: RequestInit) {
  const gz = await verified(f.url, f.sha256, f.bytes, { signal: AbortSignal.timeout(60000), ...init });
  const plain = await new Response(new Blob([gz]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer();
  free(gz);
  return checked(f, plain);
}

/** The file as zstd, or nothing where the server has none. */
async function zstd(f: DatasetFile) {
  if (!readsZstd()) return;
  loadDecoder().catch(() => {}); // Alongside the file. `fromZstd` hears of a failure.
  const url = zstdUrl(f), res = await fetch(url, { signal: AbortSignal.timeout(60000) });
  if (res.status === 404) return;
  if (!res.ok) throw new Error(`${url}: HTTP ${res.status}`);
  const frame = await res.arrayBuffer();
  const plain = await fromZstd(f, frame);
  free(frame);
  return plain;
}

/**
 * The content of a dataset's file, checked before anything is read from it. A gzip that this browser has already, from an
 * earlier visit or for offline use, is never fetched again as zstd.
 */
export async function datasetBody(f: DatasetFile): Promise<ArrayBuffer> {
  const kept = await fromGzip(f, { cache: 'only-if-cached', mode: 'same-origin' }).catch(() => undefined);
  return kept ?? (await zstd(f)) ?? fromGzip(f);
}

/** An entry for each feature of a file, read in batches. */
export async function datasetRows<T, U>(f: DatasetFile, index: (feature: T) => U): Promise<U[]> {
  const body = await datasetBody(f);
  const rows = await readFeatures(body, f.features, index);
  free(body);
  return rows;
}

export function datasetFile<T>(f: DatasetFile): Promise<T> {
  return datasetBody(f).then((body) => {
    const value = json<T>(body);
    free(body);
    return value;
  });
}
