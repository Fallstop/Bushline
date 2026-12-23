import type { LngLat } from '../lib/geo';
import type { Release } from '../lib/api';
import type { Bounds } from '../planner/model';
import { packHead } from '../map/packHead';
import { pointerOf } from '../map/topoBoot';
import { discardIndex, firstRequest, indexBytes } from '../map/packIndex';
import { sha256 } from '../lib/api';
import { rangeBytes, storeRange } from '../map/packCache';
import { areas, missing, missingHeights, missingLayers, packName, rangeKey, record, totalBytes, type Area, type Pack } from './catalog';
import { batches, validBounds } from './geometry';
import { kit, keepKit, type Kit } from './kit';
import { keptNetwork, keepNetwork, networkPointer, type Pointer } from './networkFile';
import { same } from '../planner/model';
import { heightBytes, keepHeights, parallel } from './elevation';
import { layerBytes, payloads } from './layers';
import { keepLayers } from './keepLayers';
import { newId } from '../planner/library';

export interface Quote {
  area: Area;
  kit: Kit;
  tiles: number;
  elevation: number;
  maps: number;
  network?: Pointer;
  local?: Pointer;
  available?: number;
}

async function pack(slot: Pack['slot'], bounds: Bounds, outline?: LngLat[]): Promise<Pack | undefined> {
  // An explicit visit can be pinned to a historic edition. New downloads
  // use the published pointers. Repairs take the existing receipts below.
  const pointer = await pointerOf(slot, false);
  if (!pointer) return;
  const [head, core] = await Promise.all([packHead(pointer), import('../topo/pkg/topo_web.js')]);
  await core.default();
  let result: Float64Array;
  try { result = outline ? core.tiles_under(head, new Float64Array(outline.flat())) : core.tiles_in(head,...bounds); }
  catch (err) {
    if (!core.valid_index(head)) await discardIndex(pointer,head);
    throw err;
  }
  const first = firstRequest(pointer);
  const ranges: Pack['ranges'] = [[0,first]];
  if (head.length > first) ranges.push([0,head.length]);
  for (let i = 0; i < result.length; i += 2) ranges.push([result[i],result[i+1]]);
  const headSha256 = pointer.headSha256 ?? await sha256(head);
  return { pointer: { ...pointer, headSha256 }, slot, ranges };
}

/** Size based on the actual tile index at all levels, excluding already stored byte ranges. */
export async function quote(bounds: Bounds, name: string, release: Release, tripId?: string, previous?: Area, outline?: LngLat[]): Promise<Quote> {
  if (!validBounds(bounds)) throw Error('Move to a smaller area within New Zealand.');
  const network = networkPointer(AbortSignal.timeout(9000)).catch(() => undefined);
  const held = keptNetwork().catch(() => undefined);
  const assets = kit(release);
  const set: Promise<(Pack | undefined)[]> = previous ? Promise.resolve(previous.packs) : Promise.all([pack('current',bounds,outline), pack('topo250',bounds,outline)]);
  const [files, both, pointer, local] = await Promise.all([assets,set,network,held]);
  const packs = both.filter((p): p is Pack => !!p);
  if (!packs.some(p => p.slot === 'current' && p.ranges.some(r => !!r[0]))) throw Error('No detailed Topo map here. Try an area on land.');
  const match = previous ?? (await areas()).find((r) =>
    r.packs[0].pointer.url === packs[0].pointer.url && r.outline?.length === outline?.length &&
    (!outline || outline.every((p,i) => same(p,r.outline![i]))) && r.bounds.every((x,i) => Math.abs(x-bounds[i]) < 1e-6));
  const area: Area = { name: match?.name || name, bounds, outline: previous?.outline ?? outline, packs, updated: Date.now(), complete: false,
    id: match?.id ?? newId(), heights: match?.heights, layers: match?.layers,
    bytes: totalBytes(packs) + heightBytes(match?.heights) + layerBytes(payloads(match?.layers)), tripId: tripId ?? match?.tripId };
  const estimate = await navigator.storage?.estimate?.().catch(() => undefined);
  const available = estimate?.quota && estimate.usage != null ? estimate.quota-estimate.usage : undefined;
  return { area, kit: files, tiles: totalBytes(await missing(area)), elevation: heightBytes(await missingHeights(area)),
    maps: layerBytes(await missingLayers(area)), local,
    network: pointer?.sha256 !== local?.sha256 ? pointer : undefined, available };
}

export function exclusive<T>(fn: () => Promise<T>) {
  if (!navigator.locks) return fn();
  return navigator.locks.request('bushline-offline', { ifAvailable: true }, (lock) => {
    if (!lock) throw Error('An offline map is being changed in another tab.');
    return fn();
  });
}

export interface Progress { name: string; phase: string; done: number; total: number }
export async function download(q: Quote, network: boolean, ctrl: AbortController, report: (p: Progress) => void) {
  const { area } = q;
  const { signal } = ctrl;
  const [todo, terrain, maps] = await Promise.all([missing(area),missingHeights(area),missingLayers(area)]);
  const pointer = network && q.network ? q.network : undefined;
  const progress: Progress = { name: area.name, phase: 'Saving Topo', done: 0,
    total: totalBytes(todo) + heightBytes(terrain) + layerBytes(maps) + q.kit.bytes + (pointer?.bytes ?? 0) };
  let last = 0;
  function advanced(bytes: number) {
    progress.done += bytes;
    const now = performance.now();
    if (!bytes || now-last > 90 || progress.done >= progress.total) {
      report({ ...progress });
      last = now;
    }
  }
  advanced(0);
  signal.throwIfAborted();
  // The receipt protects finished blocks during a long transfer and across restarts.
  await record(area);
  try {
    for (const pack of todo) {
      const url = pack.pointer.url, cache = await caches.open(packName(url));
      const receipt = area.packs.find(p => p.slot === pack.slot)!;
      await parallel(batches(pack), async (batch,stop) => {
        const bytes = await rangeBytes(url,batch.start,batch.end,AbortSignal.any([stop,AbortSignal.timeout(30000)]));
        if (bytes.length !== batch.end-batch.start) throw Error('A Topo tile was incomplete. Resume to try again.');
        for (const [offset,n] of batch.pieces) {
          stop.throwIfAborted();
          const part = bytes.subarray(offset-batch.start,offset-batch.start+n);
          if (offset === 0 && (n > firstRequest(pack.pointer) || !receipt.ranges.some(([at,size]) => !at && size > n))) {
            const head = await indexBytes(pack.pointer,part);
            const core = await import('../topo/pkg/topo_web.js');
            await core.default();
            if (!core.valid_index(head)) throw Error('The Topo index could not be read. Resume to try again.');
          }
          await storeRange(cache,rangeKey(url,offset,offset+n),part);
          advanced(n);
        }
      },signal);
    }
    if (terrain.length) {
      progress.phase = 'Saving elevation';
      advanced(0);
      await keepHeights(terrain, signal, advanced);
    }
    if (maps.length) {
      progress.phase = 'Saving map layers';
      advanced(0);
      await keepLayers(maps, signal, advanced);
    }
    if (pointer) {
      progress.phase = 'Saving paths & roads';
      advanced(0);
      await keepNetwork(pointer,signal);
      advanced(pointer.bytes);
    }
    progress.phase = 'Saving search and app files';
    advanced(0);
    await keepKit(q.kit, area,signal,advanced);
    signal.throwIfAborted();
    if ((await missing(area)).length || (await missingHeights(area)).length || (await missingLayers(area)).length)
      throw Error('Some map tiles were evicted. Free up storage and resume.');
    const done = { ...area, before: undefined, complete: true, updated: Date.now() };
    await record(done);
    return done;
  } catch (err) {
    ctrl.abort();
    throw err;
  }
}
