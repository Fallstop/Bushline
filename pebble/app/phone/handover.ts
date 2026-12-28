import { crc32, Writer, type Reader } from '../../common/phone/bytes.ts';
import { TELL } from '../../common/phone/messages.ts';
import type { Radio } from '../../common/phone/radio.ts';
import type { Store } from '../../common/phone/store.ts';
import type { Routes } from './routes.ts';
import type { Walks } from './walks.ts';

const HAVE = 0, SEND = 1, GIVEN = 2;  // what Bushline says. The first two are also ours
const MOST = 15;                      // in one offer
const PIECE = 200;                    // bytes
const TRIES = 6, PATIENCE_MS = 1200;  // twice as long after each

/**
 * Gives Bushline on the phone the walks and routes that its Library lacks: "LINE" in docs/formats.md.
 * The watch passes on what each says, if it has nothing else to do. We hear that as Bushline does, and
 * only then say more.
 */
export class Handover {
  private readonly radio: Radio;
  private readonly store: Store;
  private readonly walks: Walks;
  private readonly routes: Routes;
  /** The crc of each that was offered, or null until Bushline has asked. */
  private offered: { [id: number]: number } | null = null;
  /** What is being sent. It stays as it was offered, though the walk may lose detail meanwhile. */
  private going: { id: number; bytes: Uint8Array } | null = null;
  private said: Uint8Array | null = null;
  private next: Uint8Array[] = [];
  private turn = 0;

  constructor(radio: Radio, store: Store, walks: Walks, routes: Routes) {
    this.radio = radio;
    this.store = store;
    this.walks = walks;
    this.routes = routes;
  }

  /** What Bushline says. */
  told(body: Reader): void {
    const what = body.u8(), about = body.u32();
    if (what === HAVE) {
      this.meet(about);
      this.say([this.offer()]);
    } else if (what === SEND) this.say(this.pieces(about, body.u32(), body.u8()) ?? [this.offer()]);
    else if (what === GIVEN) {
      this.walks.give(about);
      this.routes.give(about);
      if (this.going?.id === about) this.going = null;
    }
  }

  /** The watch has passed this on. */
  passed(body: Reader): void {
    if (this.said && body.take(body.left).join() === this.said.join()) this.goOn();
  }

  /** There may be something new, which Bushline is told of if it has asked. */
  more(): void {
    const before = this.offered;
    if (!before) return;
    const offer = this.offer(), now = this.offered!;
    if (!Object.keys(now).some((id) => now[+id] !== before[+id])) return;
    this.next.push(offer);
    if (!this.said) this.goOn();
  }

  /** What was given to another library is new to this one. */
  private meet(library: number): void {
    if (this.store.get<number>('library') === library) return;
    this.walks.give(null);
    this.routes.give(null);
    this.store.set('library', library);
  }

  /** The newest first, as each has them. */
  private all(): { id: number; kind: number; given?: boolean }[] {
    return [
      ...this.walks.all().map(({ started, given }) => ({ id: started, kind: 0, given })),
      ...this.routes.own().map(({ id, given }) => ({ id, kind: 1, given })),
    ];
  }

  private bytes(id: number): Uint8Array | null {
    return this.going?.id === id ? this.going.bytes : this.walks.bytes(id) ?? this.routes.bytes(id);
  }

  private offer(): Uint8Array {
    const to = new Writer().u8(HAVE);
    this.offered = {};
    for (const { id, kind } of this.all().filter((one) => !one.given)) {
      const bytes = to.length < 1 + MOST * 13 && this.bytes(id);
      if (bytes) to.u32(id).u8(kind).u32(bytes.length).u32(this.offered[id] = crc32(bytes));
    }
    return to.done();
  }

  /** Null if it is no longer what was offered, or is not here. */
  private pieces(id: number, from: number, count: number): Uint8Array[] | null {
    if (!this.all().some((one) => one.id === id)) return null;
    if (this.going?.id !== id) {
      const bytes = this.bytes(id);
      if (!bytes || this.offered?.[id] !== crc32(bytes)) return null;
      this.going = { id, bytes };
    }
    const { bytes } = this.going!, all: Uint8Array[] = [];
    for (let at = from; at < bytes.length && all.length < count; at += PIECE)
      all.push(new Writer().u8(SEND).u32(id).u32(at).put(bytes.subarray(at, at + PIECE)).done());
    return all.length ? all : null;
  }

  /** In the place of all that was still to be said. */
  private say(all: Uint8Array[]): void {
    this.next = all;
    this.goOn();
  }

  private goOn(): void {
    this.said = this.next.shift() ?? null;
    this.turn++;
    if (this.said) this.send(this.said, this.turn, 0);
  }

  /** Again and again, until the watch had time to pass it on. */
  private async send(body: Uint8Array, turn: number, tries: number): Promise<void> {
    await this.radio.send(TELL.line, body);
    if (turn !== this.turn) return;
    setTimeout(() => {
      if (turn !== this.turn) return;
      if (tries + 1 < TRIES) this.send(body, turn, tries + 1);
      else {
        this.said = null;
        this.next = [];
      }
    }, PATIENCE_MS << tries);
  }
}
