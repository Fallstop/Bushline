import type { PackBlock } from '../map/packCache.ts';
import type { LngLat } from '../lib/geo.ts';
import { direct, onMainland, same, valid, type Leg, type Run, type RunKind, type Waypoint } from './model.ts';

export interface Engine {
  snap(lon: number, lat: number, radius: number): Uint8Array;
  begin(fromLon: number, fromLat: number, toLon: number, toLat: number): void;
  insert(tile: number, block: Uint8Array): void;
  step(): Uint8Array | undefined;
}

type RangeRead = (offset: number, length: number) => Promise<Uint8Array | PackBlock>;
const kinds: RunKind[] = ['track', 'route', 'cycle', 'vehicle', 'road', 'road', 'road', 'road', 'road', 'ferry', 'straight'];
const utf8 = new TextDecoder();
/** Tiles fetched for one answer. The whole network is about two thirds of this. */
const MOST_TILES = 2000;

/** The same little-endian wire format as NetWire on Android (toporender/blood/net/session.blood). */
class Bytes {
  view: DataView;
  p = 0;
  constructor(bytes: Uint8Array) { this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength); }
  byte() { return this.view.getUint8(this.p++); }
  short() { this.p += 2; return this.view.getUint16(this.p - 2, true); }
  word() { this.p += 4; return this.view.getUint32(this.p - 4, true); }
  value() { this.p += 8; return this.view.getFloat64(this.p - 8, true); }
  point(): LngLat {
    const lat = this.value(), lon = this.value();
    if (!valid([lon, lat])) throw new Error('Invalid route coordinate');
    return [lon, lat];
  }
  text() {
    const n = this.short();
    const s = utf8.decode(new Uint8Array(this.view.buffer, this.view.byteOffset + this.p, n));
    this.p += n;
    return s || undefined;
  }
  end() { if (this.p !== this.view.byteLength) throw new Error('Unexpected network response length'); }
}

/** Asks until there is an answer, again each time a tile has come: the search may go on with that one, or know better
 * what to ask for. The first tile of a list is needed, and without it there is no answer. The others are likely to be
 * needed later: one of those that does not come is asked for again only when it is. */
async function drive(engine: Engine, read: RangeRead, next: () => Uint8Array | undefined, expected: number) {
  const coming = new Map<number, Promise<void>>(), missed = new Set<number>();
  for (let asked = 0; asked < MOST_TILES;) {
    const bytes = next();
    if (!bytes) throw new Error('Missing network response');
    const view = new Bytes(bytes);
    const tag = view.byte();
    if (tag === expected) return view;
    if (tag !== 0) throw new Error('Unexpected network response');
    const count = view.word();
    if (!count || count > 8192 || bytes.length !== 5 + count * 16) throw new Error('Invalid tile list');
    for (let i = 0; i < count; i++) {
      const id = view.word(), offset = view.word(), high = view.word(), size = view.word();
      if (high || !size || size > 16 << 20) throw new Error('Invalid network offset');
      if (coming.has(id) || (i > 0 && missed.has(id))) continue;
      asked++;
      coming.set(id, read(offset, size).then((block) => {
        if (block instanceof Uint8Array) engine.insert(id, block);
        else block.decode(bytes => engine.insert(id, bytes));
      }).catch((error) => {
        if (i === 0) throw error;
        missed.add(id);
      }).finally(() => coming.delete(id)));
    }
    await Promise.race(coming.values());
  }
  throw new Error('Route too long');
}

export async function snap(engine: Engine, read: RangeRead, point: Waypoint) {
  if (!onMainland(point.at)) return point.at;
  const r = await drive(engine, read, () => engine.snap(...point.at, point.site ? 75 : 35), 2);
  const found = r.byte() === 1;
  const at = r.point();
  r.end();
  return found ? at : point.at;
}

/** `wanted` says whether the way still is. A session has one search, so one that is not must not go on in the next one's place. */
export async function follow(engine: Engine, read: RangeRead, a: LngLat, b: LngLat, wanted = () => true): Promise<Leg> {
  if (same(a, b) || !onMainland(a) || !onMainland(b)) return direct(a, b);
  function check() { if (!wanted()) throw new Error('No longer wanted'); }
  check();
  engine.begin(...a, ...b);
  const r = await drive(engine, read, () => { check(); return engine.step(); }, 1);
  const followed = r.byte() === 1;
  r.value(); // metres, including off-network links
  const count = r.word();
  const runs: Run[] = [];
  let remaining = 2_000_000;
  for (let i = 0; i < count; i++) {
    const kind = kinds[r.byte()], flags = r.byte(), metres = r.value(), name = r.text(), n = r.word();
    remaining -= n;
    if (!kind || !Number.isFinite(metres) || metres < 0 || remaining < 0) throw new Error('Invalid run');
    const line: LngLat[] = [];
    for (let j = 0; j < n; j++) line.push(r.point());
    if (n >= 2) runs.push({ kind, metres, line, name, closed: !!(flags & 4) });
  }
  r.end();
  return followed && runs.length ? { runs } : direct(a, b);
}
