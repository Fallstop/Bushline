// MapLibre asks for its ordinary release URLs. Only exact saved addresses take
// the custom protocol. All other tiles keep the direct, worker-to-CDN path.
import * as maplibregl from 'maplibre-gl';
import { areas, type Area, MAP_CHANGED } from '../offline/catalog';
import type { Bounds } from '../planner/model';
import { HEIGHTS } from '../offline/elevation';
import { keyOf, MAP_TILES, type Layer } from '../offline/layers';
import { inflate, tileId } from '../offline/pmtiles';

type Hit = { release: string; hash: string; start: number; n: number; preferred: boolean };
type Credit = { bounds: Bounds; layer: Layer; names: string[] };
let sources: Credit[] = [];

export function offlineCredits(layer: string, [w,s,e,n]: Bounds) {
  return sources.filter(c => c.layer === layer && c.bounds[2] >= w && c.bounds[0] <= e &&
    c.bounds[3] >= s && c.bounds[1] <= n).flatMap(c => c.names);
}
type Index = Map<Layer, Map<number,Hit>>;
const scheme = 'blsaved://';
let index: Index = new Map();
let heights = new Set<string>();
let request = 0;
let current = '';
const specific = new URL(location.href).searchParams.get('area');

export function heightIsSaved(url: string) {
  return heights.size > 0 && heights.has(new URL(url).pathname);
}

function install(records: Area[]) {
  const layers: Index = new Map();
  const dem = new Set<string>();
  const credits: Credit[] = [];
  // Load the newest receipt first. Only a current edition or an explicitly
  // selected area can take precedence. Retain no geometry or tile URLs.
  const focus = records.find(a => a.id === specific);
  for (const area of focus ? [focus,...records.filter(a => a !== focus)] : records) {
    for (const h of area.heights ?? []) dem.add(h.url);
    for (const {layer,release,sheets,empty,licensors} of area.layers ?? []) {
      if (licensors?.length) credits.push({layer,bounds:area.bounds,names:licensors});
      let table = layers.get(layer);
      if (!table) { table = new Map(); layers.set(layer,table); }
      const set = (id: number, hash: string, start: number, n: number) => {
        const old = table.get(id);
        if (old && (old.release === current || release !== current || old.preferred)) return;
        table.set(id, {release,hash,start,n,preferred:area === focus});
      };
      for (const s of sheets) for (const [id,off,n] of s.tiles) set(id,s.sha256,off,n);
      for (const id of empty ?? []) set(id,'',0,0);
    }
  }
  index = layers;
  heights = dem;
  sources = credits;
}

async function refresh() {
  const version = ++request;
  try {
    const saved = await areas();
    if (version === request) install(saved);
  } catch { /* Storage can be denied independently of ordinary map requests. */ }
}

export function localRequests(overview?: (url: string) => {url:string}) {
  return (url: string) => {
    const original = overview?.(url) ?? {url};
    if (!index.size || original.url !== url) return original;
    const hit = lookup(url);
    return hit ? { url:scheme+url } : original;
  };
}

const pattern = /^\/v1\/r\/[A-Za-z0-9_.-]+\/t\/(osm|satellite|aerial)\/(\d{1,2})\/(\d{1,8})\/(\d{1,8})$/;
function lookup(url: string) {
  if (!url.startsWith(location.origin+'/v1/r/')) return;
  const match = pattern.exec(url.slice(location.origin.length));
  if (!match) return;
  const layer = match[1] as Layer, z = +match[2], x = +match[3], y = +match[4];
  if (z > 26 || x >= 2**z || y >= 2**z) return;
  const item = index.get(layer)?.get(tileId(z,x,y));
  if (item) return { item, vector: layer === 'osm' };
}

/** Read the small Layers card through the same address table as the map.
 * Null means the archive explicitly has no image at this address. */
export async function savedPhoto(url: string): Promise<Blob | null | undefined> {
  if (!index.size) return;
  const hit = lookup(new URL(url, location.origin).href);
  if (!hit || hit.vector) return;
  const { hash, start, n } = hit.item;
  if (!n) return null;
  const saved = await caches.match(keyOf(hash,start,n),{ cacheName:MAP_TILES });
  if (!saved) return;
  const blob = await saved.blob();
  if (blob.size === n) return blob.slice(0,n,'image/avif');
}

async function initial() {
  if (await caches.has(MAP_TILES) || await caches.has(HEIGHTS)) return areas();
  return [];
}
let first: Promise<Area[]> | undefined = initial().catch(() => []);

export async function registerLocalTiles(release: string, reload: () => void) {
  if (!first) return;
  current = release;
  const prepared = first;
  first = undefined;
  if (typeof BroadcastChannel !== 'undefined') {
    const updates = new BroadcastChannel(MAP_CHANGED);
    updates.onmessage = () => { void refresh().then(reload); };
  }
  window.addEventListener(MAP_CHANGED,() => { void refresh().then(reload); });
  maplibregl.addProtocol('blsaved',async ({url},abort) => {
    const original = url.slice(scheme.length);
    if (!original.startsWith(location.origin+'/v1/r/') || !pattern.test(original.slice(location.origin.length)))
      throw Error('Invalid saved tile address.');
    const hit = lookup(original);
    const signal = abort.signal;
    async function online() {
      const res = await fetch(original,{signal,redirect:'error'});
      if (!res.ok) throw Error('Map tile unavailable.');
      return {data: res.status === 204 ? new ArrayBuffer(0) : await res.arrayBuffer()};
    }
    if (!hit) return online(); // an area was removed while a tile was queued
    const { release,hash,start,n,preferred } = hit.item;
    const older = release !== current && !preferred && navigator.onLine;
    if (older) {
      try { return await online(); }
      catch { signal.throwIfAborted(); }
    }
    if (!n) return { data: new ArrayBuffer(0) };
    const saved = await caches.match(keyOf(hash,start,n),{cacheName:MAP_TILES}).catch(() => undefined);
    if (saved) {
      try {
        const raw = await saved.arrayBuffer();
        signal.throwIfAborted();
        if (raw.byteLength === n)
          return {data: hit.vector ? await inflate(raw,undefined,signal) : raw};
      } catch { signal.throwIfAborted(); }
    }
    if (older) throw Error('Saved map tile unavailable.');
    return online();
  });
  const saved = await prepared;
  if (!request) install(saved);
}
