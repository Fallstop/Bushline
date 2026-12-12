import { HEIGHTS, type HeightTile } from './elevation.ts';
import { keyOf, layerBytes, MAP_TILES, payloads, storedTiles, type LayerPlan } from './layers.ts';
import type { LngLat } from '../lib/geo.ts';
// One small receipt per area. Normal map workers read these only when trimming a full cache
// or seeing a new pack revision. A tile shared by two maps occupies one Cache entry.
import type { TopoPointer } from '../map/topoBoot';
import type { Bounds } from '../planner/model';

export type Pack = { slot: 'current' | 'topo250'; pointer: TopoPointer; ranges: [number, number][] };
export interface Area {
  id: string;
  name: string;
  bounds: Bounds;
  outline?: LngLat[];
  packs: Pack[];
  heights?: HeightTile[];
  layers?: LayerPlan[];
  // Additions append to the existing layer list. A pause needs only this
  // small checkpoint to roll back without duplicating a receipt.
  before?: { name: string; layers: number; heights: boolean; bytes: number };
  bytes: number;
  updated: number;
  complete: boolean;
  tripId?: string;
}
export const MAP_CHANGED = 'bushline-map-changed';
function notifyClients() {
  if (typeof BroadcastChannel !== 'undefined') {
    const channel = new BroadcastChannel(MAP_CHANGED);
    channel.postMessage(null);
    channel.close();
  } else if (typeof window !== 'undefined') window.dispatchEvent(new Event(MAP_CHANGED));
}

export const SHELL = 'bushline-field-v1';
const INDEX = 'bushline-areas-v1';
const areaKey = (id: string) => '/_bushline/map/' + id;
export const packName = (url: string) => 'bushline-pack-' + url.slice(url.lastIndexOf('/')+1);
export const rangeKey = (url: string, start: number, end: number) => url + '?bytes=' + start + '-' + (end-1);

export async function readArea(id: string): Promise<Area | undefined> {
  if (!/^[a-f0-9]{32}$/.test(id)) return;
  const index = await caches.open(INDEX);
  return (await index.match(areaKey(id)))?.json();
}

export async function areas(): Promise<Area[]> {
  if (!await caches.has(INDEX)) return [];
  const index = await caches.open(INDEX);
  const receipts = await Promise.all((await index.matchAll()).map((r) => r.json() as Promise<Area>));
  return receipts.sort((a,b) => b.updated-a.updated);
}

export async function record(area: Area) {
  const index = await caches.open(INDEX);
  await index.put(areaKey(area.id), Response.json(area));
  if (area.complete && (area.layers?.length || area.heights?.length)) notifyClients();
}

export function pinned(records: Area[], cacheName: string): Set<string> {
  const keep = new Set<string>();
  for (const area of records) for (const { pointer, ranges } of area.packs) {
    if (packName(pointer.url) !== cacheName) continue;
    for (const [start,length] of ranges) keep.add(rangeKey(pointer.url, start, start+length));
  }
  return keep;
}

export function addingLayers(saved: Area, next: Area): Area {
  if (saved.before) return { ...next, before:saved.before };
  const layers = saved.layers?.length ?? 0;
  if (!saved.complete || ((next.layers?.length ?? 0) <= layers && (!next.heights || saved.heights))) return next;
  return { ...next, before:{ name:saved.name, layers, heights:!!saved.heights, bytes:saved.bytes } };
}

export function originalArea(area: Area): Area | undefined {
  const b = area.before;
  if (!b || area.complete || b.layers > (area.layers?.length ?? 0)) return;
  return { ...area, name:b.name, layers:b.layers ? area.layers?.slice(0,b.layers) : undefined,
    heights:b.heights ? area.heights : undefined, bytes:b.bytes, before:undefined, complete:true, updated:Date.now() };
}

export async function forget(area: Area, restore?: Area) {
  const index = await caches.open(INDEX);
  const others = (await areas()).filter((r) => r.id !== area.id);
  if (restore) others.push(restore);
  // Keep the receipt until the last operation succeeds. An interrupted delete can be retried.
  for (const { pointer, ranges } of area.packs) {
    const name = packName(pointer.url), keep = pinned(others, name);
    if (!await caches.has(name)) continue;
    const cache = await caches.open(name);
    for (let i = 0; i < ranges.length; i += 16) {
      await Promise.all(ranges.slice(i,i+16).map(([start,length]) => {
        const key = rangeKey(pointer.url,start,start+length);
        return keep.has(key) || start === 0 ? undefined : cache.delete(key);
      }));
    }
  }
  if (area.heights?.length && await caches.has(HEIGHTS)) {
    const keep = new Set(others.flatMap(a => a.heights?.map(t => t.url) ?? []));
    if (!keep.size) await caches.delete(HEIGHTS);
    else {
      const cache = await caches.open(HEIGHTS);
      for (const t of area.heights) if (!keep.has(t.url)) await cache.delete(t.url);
    }
  }
  if (area.layers?.length && await caches.has(MAP_TILES)) {
    const keep = new Set<string>();
    for (const s of payloads(others.flatMap(r => r.layers ?? []))) {
      for (const [,off,n] of s.tiles) keep.add(keyOf(s.sha256,off,n));
    }
    if (!keep.size) await caches.delete(MAP_TILES);
    else {
      const cache = await caches.open(MAP_TILES);
      for (const s of payloads(area.layers, keep)) for (let i = 0; i < s.tiles.length; i += 16) {
        await Promise.all(s.tiles.slice(i,i+16).map(([,off,n]) => cache.delete(keyOf(s.sha256,off,n))));
      }
    }
  }
  if (restore) await index.put(areaKey(area.id),Response.json(restore));
  else await index.delete(areaKey(area.id));
  if (area.layers?.length || area.heights?.length) notifyClients();
  if (!others.length) await caches.delete(SHELL);
}

/** Browser-managed storage can be evicted at any time. Check every expected key on open. */
async function scan(url: string) {
  const cache = await caches.open(packName(url));
  const keys = await cache.keys();
  const held = new Set<string>();
  for (const key of keys) {
    const offset = key.url.indexOf('?bytes=');
    if (offset >= 0) held.add(key.url.slice(offset));
  }
  return held;
}

type Scans = Map<string, Promise<Set<string>>>;
export async function missing(area: Area, scans: Scans = new Map()): Promise<Pack[]> {
  const result: Pack[] = [];
  for (const pack of area.packs) {
    const url = pack.pointer.url;
    if (!scans.has(url)) scans.set(url, scan(url));
    const held = await scans.get(url)!;
    const ranges = pack.ranges.filter(([start,bytes]) => !held.has(rangeKey('',start,start+bytes)));
    if (ranges.length) result.push({ ...pack, ranges });
  }
  return result;
}

export async function missingHeights(area: Area, scans: Scans = new Map()): Promise<HeightTile[]> {
  if (!area.heights?.length) return [];
  if (!scans.has(HEIGHTS)) scans.set(HEIGHTS, (async () => {
    if (!await caches.has(HEIGHTS)) return new Set<string>();
    const cache = await caches.open(HEIGHTS);
    return new Set((await cache.keys()).map(r => new URL(r.url).pathname));
  })());
  const kept = await scans.get(HEIGHTS)!;
  return area.heights.filter(t => !kept.has(t.url));
}

export async function missingLayers(area: Area, scans: Scans = new Map()) {
  if (!area.layers?.length) return [];
  if (!scans.has(MAP_TILES)) scans.set(MAP_TILES,storedTiles());
  return payloads(area.layers, await scans.get(MAP_TILES));
}

/** Share an immutable inventory only for this pass. A later open rechecks actual storage. */
export function checkedAreas(entries: Area[], hasKit: boolean): Promise<Area[]> {
  const scans: Scans = new Map();
  return Promise.all(entries.map(async (a) =>
    a.complete && (!hasKit || (await missing(a, scans)).length || (await missingHeights(a, scans)).length ||
      (await missingLayers(a, scans)).length) ? { ...a, complete: false } : a));
}

export function totalBytes(packs: Pack[]) {
  return packs.reduce((n, pack) => n + pack.ranges.reduce((m, r) => m+r[1],0), 0);
}

export function storageBytes(records: Area[]) {
  let bytes = 0;
  const seen = new Set<string>();
  for (const area of records) for (const pack of area.packs) for (const [start, length] of pack.ranges) {
    const key = rangeKey(pack.pointer.url,start,start+length);
    if (!seen.has(key)) { seen.add(key); bytes += length; }
  }
  for (const area of records) for (const tile of area.heights ?? []) {
    if (!seen.has(tile.url)) { seen.add(tile.url); bytes += tile.bytes; }
  }
  return bytes + layerBytes(payloads(records.flatMap(r => r.layers ?? [])));
}
