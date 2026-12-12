import type { Cell, LayerJson } from '../lib/api.ts';
import type { LngLat } from '../lib/geo.ts';
import type { Bounds } from '../planner/model.ts';
import { parallel, tileWindow, type Address } from './elevation.ts';
import { locate, tileId, type Archive, type Block } from './pmtiles.ts';

export type Layer = 'osm' | 'satellite' | 'aerial';
export type Sheet = Archive & { tiles: Block[] };
export interface LayerPlan {
  layer: Layer;
  release: string;
  sheets: Sheet[];
  empty?: number[];
  licensors?: string[];
}
export const MAP_TILES = 'bushline-map-tiles-v1';
export const SPECS = {
  osm: { title:'Streets & paths', border:128, limit:512, maxZoom:14 },
  satellite: { title:'Satellite', border:32, limit:512, maxZoom:12 },
  aerial: { title:'Aerial photos', border:16, limit:2048, maxZoom:18 },
} as const;

export function addresses(id: Layer, metadata: LayerJson | undefined, bounds: Bounds, outline?: LngLat[]) {
  if (!metadata) return;
  const { minzoom, maxzoom, bushline: b } = metadata;
  const spec = SPECS[id];
  if (!Number.isInteger(minzoom) || minzoom < 0 || !Number.isInteger(maxzoom) || maxzoom < minzoom ||
      maxzoom > spec.maxZoom || b.tileSize !== 512 || b.format !== (id === 'osm' ? 'mvt' : 'avif')) return;
  const list: Address[] = [];
  // Reject too wide a shape before requesting any indexes. The halo protects
  // street labels and sampling along a tile edge (same widths as Android).
  for (let z = maxzoom; z >= minzoom; z--) {
    const rows = tileWindow(z,spec.border / b.tileSize,spec.limit - list.length,bounds,outline);
    if (!rows) return;
    for (const row of rows) list.push(row);
  }
  return list.reverse();
}

export interface CellSet { cellZoom: number; cells: Cell[] }
export function groupTiles(data: LayerJson, set: CellSet, addresses: Address[]) {
  const { cellZoom, cells } = set;
  if (cellZoom !== data.bushline.cellZoom || !Number.isInteger(cellZoom) || cellZoom < 0 || cellZoom > data.maxzoom)
    throw Error('The map cell index has a different zoom.');
  const width = 2**cellZoom;
  const index = new Map(cells.map(c => [c.y*width+c.x,c]));
  const requests = new Map<string,Archive & { ids: number[] }>();
  for (const [z,x,y] of addresses) {
    const shift = z - cellZoom;
    const c = shift < 0 ? data.bushline.overview : index.get((y >> shift)*width + (x >> shift));
    if (!c || z < c.minzoom || z > c.maxzoom) continue;
    const { sha256, bytes } = c;
    if (!sha256 || !/^[a-f0-9]{64}$/.test(sha256) || !bytes || !Number.isSafeInteger(bytes) || bytes < 127)
      throw Error('Incomplete map cell index.');
    const request = requests.get(sha256) ?? {sha256, bytes, ids:[]};
    request.ids.push(tileId(z,x,y));
    requests.set(sha256,request);
  }
  return [...requests.values()];
}

/** The verified cell index names each immutable archive. At quote time
 * fetch only its index, never a tile payload or the entire archive. */
export async function planLayer(layer: Layer, release: string, data: LayerJson, set: CellSet, tiles: Address[],
    signal: AbortSignal, lookup = locate): Promise<LayerPlan> {
  const jobs = groupTiles(data,set,tiles);
  const sheets: Sheet[] = [];
  await parallel(jobs, async ({ sha256, bytes, ids }, stop) => {
    const matches = await lookup({sha256,bytes},ids,layer === 'osm',stop);
    if (matches.length) sheets.push({sha256,bytes,tiles:matches});
  },signal);
  if (!sheets.length) throw Error('No '+SPECS[layer].title.toLowerCase()+' tiles cover this area.');
  sheets.sort((a,b) => a.sha256.localeCompare(b.sha256));
  const absent = new Set(tiles.map(t => tileId(...t)));
  const hashes = new Set<string>();
  for (const s of sheets) {
    hashes.add(s.sha256);
    for (const [id] of s.tiles) absent.delete(id);
  }
  // A missing address in a published directory is a real gap. Remember
  // it so MapLibre needn't wait for a server to return an empty tile.
  const empty = absent.size ? [...absent] : undefined;
  const ids = new Set<string>();
  for (const cell of set.cells) if (cell.sha256 && hashes.has(cell.sha256)) {
    for (const id of cell.sourceIds) ids.add(id);
  }
  const sources = metadataSources(data,ids);
  return { layer, release, sheets, empty, licensors: sources };
}

function metadataSources(data: LayerJson, ids: Set<string>) {
  const sources = data.bushline.sources.filter(s => !ids.size || ids.has(s.id));
  return [...new Set(sources.flatMap(s => s.licensors))];
}

export function keyOf(hash: string, start: number, bytes: number) {
  return '/_bushline/tile/'+hash+'/'+start+'-'+bytes;
}

/** PMTiles can encode several coordinates with the same payload. Keep
 * every coordinate in the receipt, and store its payload only once. */
export function payloads(plans: LayerPlan[] | undefined, held?: ReadonlySet<string>) {
  const seen = new Set<string>();
  const result = new Map<string,Sheet>();
  for (const layer of plans ?? []) for (const s of layer.sheets) {
    for (const tile of s.tiles) {
      const name = keyOf(s.sha256,tile[1],tile[2]);
      if (held?.has(name) || seen.has(name)) continue;
      seen.add(name);
      let sheet = result.get(s.sha256);
      if (!sheet) {
        sheet = {sha256:s.sha256,bytes:s.bytes,tiles:[]};
        result.set(s.sha256,sheet);
      }
      sheet.tiles.push(tile);
    }
  }
  return [...result.values()];
}

export function layerBytes(sheets: Sheet[]) {
  let n = 0;
  for (const s of sheets) for (const t of s.tiles) n += t[2];
  return n;
}

export async function storedTiles() {
  const held = new Set<string>();
  if (await caches.has(MAP_TILES)) {
    for (const r of await (await caches.open(MAP_TILES)).keys()) held.add(new URL(r.url).pathname);
  }
  return held;
}
