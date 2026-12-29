/// <reference lib="webworker" />
import init, { WalkSession } from '../topo/pkg/topo_net_web.js';
import { keepOnlyPacks, packRange, type PackBlock } from '../map/packCache';
import { keptNetwork, networkPointer } from '../offline/networkFile';
import { follow, snap } from './network';
import { direct, same, type Leg, type Waypoint } from './model';
import type { LngLat } from '../lib/geo';

const ctx = self as unknown as DedicatedWorkerGlobalScope;
let instance: ReturnType<typeof open> | null = null;
const network = () => instance ??= open().catch((e) => { instance = null; throw e; });
// A plan has begun, so its first leg is coming.
network().catch(() => {});

async function open() {
  const wasm = init();
  wasm.catch(() => {});
  const local = await keptNetwork().catch(() => undefined);
  const { url, bytes } = local ?? await networkPointer(AbortSignal.timeout(8000));
  /** Ranges on their way, by where they start: both ends of a leg often lie in one tile. */
  const coming = new Map<number, Promise<PackBlock>>();
  async function read(offset: number, count: number) {
    if (count <= 0 || offset < 0 || offset + count > bytes) throw new Error('Network range outside file');
    if (local) return new Uint8Array(await local.file.slice(offset,offset+count).arrayBuffer());
    let block = coming.get(offset);
    if (!block) {
      // Up to twenty share the link.
      block = packRange(url, offset, offset + count, AbortSignal.timeout(12000)).finally(() => coming.delete(offset));
      coming.set(offset, block);
    }
    return block;
  }
  const [prefix] = await Promise.all([read(0, Math.min(bytes, 16384)), wasm]);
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

async function route(a: Waypoint, b: Waypoint, wanted: () => boolean) {
  const { engine, read, place } = await network();
  const [from, to] = await Promise.all([place(a), place(b)]);
  // Two off-road points can snap to the very same junction. Keep the measured separation in that case.
  return same(from, to) ? direct(a.at, b.at) : follow(engine, read, from, to, wanted);
}

/** The first point of a plan, whose surroundings the first leg will need, or a leg. Either ends the leg before it. */
export type Ask = { a?: Waypoint; b?: Waypoint; pair?: string };
export type Answer = { pair?: string; leg: Leg };

let latest = 0;
ctx.onmessage = async ({ data: { a, b, pair } }: MessageEvent<Ask>) => {
  const turn = ++latest;
  if (!a) return;
  if (!b) return void network().then(({ place }) => place(a)).catch(() => {});
  const leg = await route(a, b, () => turn === latest).catch(() => direct(a.at, b.at, true));
  if (turn === latest) ctx.postMessage({ pair, leg } satisfies Answer);
};
