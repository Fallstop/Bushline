import { crc32, utf8 } from './bytes.ts';
import { Heights } from './heights.ts';
import { after, HttpError, jsonSince, read } from './http.ts';
import { Network } from './network.ts';
import { GridPack, type PackFile, type Read } from './pack.ts';
import type { Store } from './store.ts';
import { splitBlock } from './tiles.ts';
import type { Place } from './where.ts';

const DAY_MS = 86400000;
const KEEP_BLOCKS = 32;
const CACHED_READ = 16384;
const LIST_WAIT_MS = 3000, LIST_AGAIN_MS = 5 * 60000;  // for a newer list, when the last one will do
const GROUND_WAIT_MS = 1500, LATE_WAIT_MS = 50;        // of a position for its height, and while an earlier one still waits
const REST_MS = 60000;                                 // for a server that could not give us a height
const SURE_M = 25, DRIFT_M = 5;

/** Of a time in the past. A clock that was ahead then must not put things off for as long. */
const within = (ms: number, time: number) => Math.abs(Date.now() - time) < ms;

interface Held<T> { files: T; etag: string | null; checked: number }

/** A document that says what the server has. The last answer serves with no signal or a slow one, and is checked once a day. */
class Listed<T> {
  held: Held<T> | null;
  private readonly store: Store;
  private readonly name: string;
  private readonly changed: (now: T, before: T | null) => void;
  private readonly sound: (it: T) => boolean;
  private asking: Promise<T> | null = null;
  private asked = 0;

  /** One that is not `sound` is as good as no answer. */
  constructor(store: Store, name: string, sound: (it: T) => boolean, changed: (now: T, before: T | null) => void = () => {}) {
    this.store = store;
    this.name = name;
    this.sound = sound;
    this.changed = changed;
    const held = store.get<Held<T>>(name);
    this.held = held && held.files && sound(held.files) ? held : null;
  }

  async get(): Promise<T> {
    const { held } = this;
    if (held && (within(DAY_MS, held.checked) || within(LIST_AGAIN_MS, this.asked))) return held.files;
    if (!this.asking) {
      const done = () => { this.asking = null; };
      this.asked = Date.now();
      this.asking = this.check(held);
      this.asking.then(done, done);
    }
    return held ? Promise.race([this.asking.catch(() => held.files), after(LIST_WAIT_MS, held.files)]) : this.asking;
  }

  private async check(held: Held<T> | null): Promise<T> {
    const fresh = await jsonSince<T>(`${ORIGIN}/topo/${this.name}.json`, held && held.etag);
    if (fresh && !(fresh.body && this.sound(fresh.body))) throw new HttpError('Not what was asked for', 200);
    const files = fresh ? fresh.body : held!.files;
    this.held = { files, etag: fresh ? fresh.etag : held!.etag, checked: Date.now() };
    this.store.set(this.name, this.held);
    this.changed(files, held && held.files);
    return files;
  }
}

interface WatchFiles { map: PackFile; heights: PackFile }
const named = (file: { url: string } | undefined) => !!file && typeof file.url === 'string';

/** What the server has for the watch, each opened when first wanted. */
export class Files {
  private readonly store: Store;
  private readonly list: Listed<WatchFiles>;
  private readonly tracks: Listed<{ url: string }>;
  private readonly opened: { [what: string]: { url: string; it: Promise<any> } } = {};
  private failed = 0;
  private waiting = false;
  private over: number | null;

  /** `changed` is called when there is a new map, whose tiles do not go with the old one's. */
  constructor(store: Store, changed: () => void) {
    this.store = store;
    this.over = store.get<number>('over');
    this.list = new Listed<WatchFiles>(store, 'watch', (all) => named(all.map) && named(all.heights), (now, before) => {
      if (now.map.url !== before?.map.url) changed();
    });
    this.tracks = new Listed<{ url: string }>(store, 'network', named);
  }

  /** Tells one edition of the map from another. 0 before we have heard of any. */
  mapId(): number {
    const { held } = this.list;
    return held ? crc32(utf8(held.files.map.url)) : 0;
  }

  async map(): Promise<GridPack<Uint8Array[]>> {
    const { map } = await this.list.get();
    return this.open('map', map.url, () => new GridPack(this.read, map, splitBlock, KEEP_BLOCKS));
  }

  /** For a route, which is worth asking the server for whatever became of the last position's height. */
  heights(): Promise<Heights> {
    this.failed = 0;
    return this.ground();
  }

  async network(): Promise<Network> {
    const { url } = await this.tracks.get();
    return this.open('network', url, () => Network.open(this.read, url));
  }

  /** The line of a walk, as a Route blob, from the file places.json names. */
  walk(file: string, offset: number, length: number): Promise<Uint8Array> {
    return this.read('/topo/' + file, offset, offset + length - 1);
  }

  /**
   * Of the ground, or if that is not to be had soon, by the phone. A phone may measure from the
   * ellipsoid, some 5 to 38 m under our sea, so what it was over the ground before comes off.
   */
  async height(p: Place): Promise<number | null> {
    const ground = this.ground().then((all) => all.heightAt(p.e, p.n)).then((height) => {
      this.waiting = false;
      if (height !== undefined && p.height !== null && p.accuracy <= SURE_M) this.compare(p.height - height);
      return height;
    });
    const late = after(this.waiting ? LATE_WAIT_MS : GROUND_WAIT_MS, undefined);
    this.waiting = true;
    const height = await Promise.race([ground.catch(() => undefined), late]);
    return height ?? (p.height === null || this.over === null ? null : p.height - this.over);
  }

  private compare(over: number): void {
    this.over = this.over === null ? over : this.over + (over - this.over) / 8;
    if (Math.abs((this.store.get<number>('over') ?? Infinity) - this.over) > DRIFT_M) this.store.set('over', Math.round(this.over));
  }

  private async ground(): Promise<Heights> {
    const list = () => this.list.get();
    const { heights } = await (this.list.held ? list() : this.spared(list));
    return this.open('heights', heights.url, () => new Heights(this.readGround, heights));
  }

  /** Asks the server for the ground's height, unless it could not give one just now. */
  private async spared<T>(ask: () => Promise<T>): Promise<T> {
    if (within(REST_MS, this.failed)) throw new HttpError('Not asked', 0);
    try {
      return await ask();
    } catch (error) {
      this.failed = Date.now();
      throw error;
    }
  }

  private readonly read: Read = (url, first, last) => this.keep(url, first, last, () => read(ORIGIN + url, first, last));
  private readonly readGround: Read = (url, first, last) => this.keep(url, first, last, () => this.spared(() => read(ORIGIN + url, first, last)));

  /** A part of a file that never changes, so what was read once is kept. */
  private async keep(url: string, first: number, last: number, ask: () => Promise<Uint8Array>): Promise<Uint8Array> {
    // The name holds the file's hash, and no two files share one.
    const key = `${url.slice(-20)}:${first}-${last}`;
    const held = this.store.bytes(key);
    if (held) return held;
    const bytes = await ask();
    if (bytes.length <= CACHED_READ) this.store.put(key, bytes);
    return bytes;
  }

  private open<T>(what: string, url: string, make: () => T | Promise<T>): Promise<T> {
    const held = this.opened[what];
    if (held && held.url === url) return held.it;
    const mine = this.opened[what] = { url, it: Promise.resolve().then(make) };
    mine.it.catch(() => { if (this.opened[what] === mine) delete this.opened[what]; });
    return mine.it;
  }
}
