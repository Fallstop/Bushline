/// <reference lib="webworker" />
import init, { WalkSession } from '../topo/pkg/topo_net_web.js';
import { keepOnlyPacks, packRange } from '../map/packCache';
import { keptNetwork, networkPointer } from '../offline/networkFile';
import { follow, snap } from './network';
import { direct, same, type Waypoint } from './model';
import type { LngLat } from '../lib/geo';

const ctx = self as unknown as DedicatedWorkerGlobalScope;
let instance: Promise<Awaited<ReturnType<typeof open>>> | null = null;
const wasm = init();

async function open() {
  const local = await keptNetwork().catch(() => undefined);
  const { url, bytes } = local ?? await networkPointer(AbortSignal.timeout(8000));
  async function read(offset: number, count: number) {
    if (count <= 0 || offset < 0 || offset + count > bytes) throw new Error('Network range outside file');
    if (local) return new Uint8Array(await local.file.slice(offset,offset+count).arrayBuffer());
    return packRange(url, offset, offset + count, AbortSignal.timeout(8000));
  }
  const [prefix] = await Promise.all([read(0, Math.min(bytes, 65536)), wasm]);
  function header(b: Uint8Array) {
    const n = new DataView(b.buffer,b.byteOffset).getUint32(8,true);
    if (n < 12 || n > bytes || n > 4 << 20) throw Error('Invalid network header');
    return n <= b.length ? new WalkSession(b.subarray(0,n)) : n;
  }
  const first = prefix instanceof Uint8Array ? header(prefix) : prefix.decode(header);
  let engine: WalkSession;
  if (typeof first === 'number') {
    const full = await read(0,first);
    engine = full instanceof Uint8Array ? new WalkSession(full) : full.decode(b => new WalkSession(b));
  } else engine = first;
  void keepOnlyPacks([url], '.tnk');
  const positions = new Map<string, LngLat>();
  async function place(point: Waypoint) {
    const key = String(point.at) + (point.site ? 'h' : '');
    const existing = positions.get(key);
    if (existing) return existing;
    const at = await snap(engine, read, point);
    if (positions.size > 1024) positions.clear();
    positions.set(key, at);
    return at;
  }
  return { engine, read, place };
}

async function route(a: Waypoint, b: Waypoint) {
  const { engine, read, place } = await (instance ??= open().catch((e) => { instance = null; throw e; }));
  const from = await place(a);
  const to = await place(b);
  // Two off-road points can snap to the very same junction. Keep the measured separation in that case.
  return same(from, to) ? direct(a.at, b.at) : follow(engine, read, from, to);
}

ctx.onmessage = async ({ data: { a, b } }: MessageEvent<{ a: Waypoint; b: Waypoint }>) => {
  // The owner sends one pair at a time, so a burst of taps never interleaves two native searches.
  try { ctx.postMessage(await route(a, b)); }
  catch { ctx.postMessage(direct(a.at, b.at, true)); }
};
