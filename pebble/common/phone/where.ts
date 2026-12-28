import { ASK, SORRY, TELL, WHERE } from './messages.ts';
import { Writer } from './bytes.ts';
import { inside, toNztm } from './geo.ts';
import type { Radio } from './radio.ts';

const NO_HEIGHT = -32768, NO_COURSE = 0xffff, NO_SPEED = 0xffff;
// Younger than the time between two of the face's questions, or a walker is told the last place again.
const CHEAP = { maximumAge: 4 * 60000, timeout: 12000 };
const GOOD_ENOUGH = 25, PATIENCE_MS = 45000, CLEARLY = 0.75;
const UNKNOWN_M = 100;      // what we say of a position that does not say how good it is
const AGAIN_MS = 15000;     // after a failure
const OLD_S = 5;
// Each message keeps the watch's radio at its fastest for 10 s. A watch that asks for a position this
// seldom is not being looked at, and gets them two at a time.
const UNSEEN_S = 10;

export interface Place { e: number; n: number; lon: number; lat: number; accuracy: number; height: number | null; speed: number | null; course: number | null; time: number }

/** The phone app's position objects have no time of their own, and write a missing height as 0. */
export function place({ coords }: Position, now: number): Place {
  const { longitude: lon, latitude: lat, altitude, accuracy, speed, heading } = coords;
  const [e, n] = toNztm([lon, lat]);
  const known = (v: number | null | undefined) => (v == null || v < 0 || v !== v ? null : v);
  return { e: Math.round(e), n: Math.round(n), lon, lat, accuracy: accuracy ?? UNKNOWN_M, height: altitude ? altitude : null, speed: known(speed), course: known(heading), time: Math.round(now / 1000) };
}

export function writeFix(p: Place, height = p.height): Uint8Array {
  const within = (v: number, most: number) => Math.max(0, Math.min(most, Math.round(v)));
  const mapped = inside(p.e, p.n);
  return new Writer().i32(mapped ? p.e : 0).i32(mapped ? p.n : 0).u32(p.time).u16(within(p.accuracy, 0xffff))
    .i16(height === null ? NO_HEIGHT : Math.round(height))
    .u16(p.speed === null ? NO_SPEED : within(p.speed * 100, 0xfffe))
    .u16(p.course === null ? NO_COURSE : Math.round(p.course * 65536 / 360) % 65535)
    .i32(Math.round(p.lat * 1e5)).i32(Math.round(p.lon * 1e5)).done();
}

/** Answers the watch's questions about position. `height` is of the ground there, and `seen` hears of every fix. */
export class Where {
  private readonly radio: Radio;
  private readonly height: (p: Place) => Promise<number | null>;
  private readonly seen: (p: Place, height: number | null) => void;
  private turn = 0;                      // counts what was asked, so that late answers are known for such
  private watching: number | null = null;
  private again = 0;                     // the timer after a failure
  private trouble = 0;                   // the last told, and not told twice
  private first = true;                  // the next position is the first since then
  private last = { what: '', at: 0 };
  private every = 0;                     // seconds between them, while they come without end
  private together = 1;                  // fixes to a message
  private held: Uint8Array[] = [];
  private order: Promise<void> = Promise.resolve();

  constructor(radio: Radio, height: (p: Place) => Promise<number | null>, seen: (p: Place, height: number | null) => void = () => {}) {
    this.radio = radio;
    this.height = height;
    this.seen = seen;
  }

  ask(how: number, seconds: number): void {
    const every = how === WHERE.live ? Math.max(1, seconds) : 0;
    // The watch asks again each time we greet it, and a GPS that is still searching must not begin anew.
    if (every && every === this.every && !this.trouble) return this.pass();
    this.stop();
    this.every = every;
    this.trouble = 0;
    this.first = true;
    this.together = 1;
    this.pass();
    if (how === WHERE.cheap) navigator.geolocation.getCurrentPosition(...this.take((p) => this.tell(p), () => {}), CHEAP);
    if (how === WHERE.once) this.once();
    if (every) this.live(every);
  }

  stop(): void {
    this.turn++;
    this.every = 0;
    clearTimeout(this.again);
    if (this.watching !== null) navigator.geolocation.clearWatch(this.watching);
    this.watching = null;
  }

  private live(seconds: number): void {
    let last = 0, count = 0;
    if (seconds >= UNSEEN_S) this.together = 2;
    this.watch((p) => {
      // An iPhone gives one a second, however few are asked for.
      if (Math.abs(Date.now() - last) < seconds * 900) return;
      // Its first may be an old one, so the second is not kept waiting.
      if (count++) last = Date.now();
      this.tell(p);
    }, seconds);
  }

  /** getCurrentPosition never asks for GPS, so under trees it would answer with something old. */
  private once(): void {
    const { turn } = this;
    let best = Infinity;
    this.watch((p) => {
      // One that is hardly better tells the watch nothing, and costs it a message.
      if (p.accuracy > Math.max(GOOD_ENOUGH, best * CLEARLY)) return;
      this.tell(p);
      if (Date.now() / 1000 - p.time > OLD_S) return;
      best = p.accuracy;
      if (best <= GOOD_ENOUGH) this.stop();
    }, 1);
    setTimeout(() => {
      if (turn !== this.turn) return;
      this.stop();
      if (best === Infinity && !this.trouble) this.sorry(SORRY.noFix);
    }, PATIENCE_MS);
  }

  /** Android ends a watch that fails, so it is started again: the wearer may have turned location on since. */
  private watch(take: (p: Place) => void, seconds: number): void {
    const start = () => {
      this.watching = navigator.geolocation.watchPosition(...this.take(take, again), { enableHighAccuracy: true, frequency: seconds * 1000 });
    };
    const again = () => {
      this.again = setTimeout(() => {
        if (this.watching !== null) navigator.geolocation.clearWatch(this.watching);
        this.first = true;
        start();
      }, AGAIN_MS);
    };
    start();
  }

  /** What to do with a position, and with a failure, until something else is asked. */
  private take(use: (p: Place) => void, failed: () => void): [(p: Position) => void, (e: { message?: string }) => void] {
    const { turn } = this;
    return [(position) => {
      if (turn !== this.turn) return;
      clearTimeout(this.again);
      // So an iPhone marks a position it does not have.
      if (position.coords.accuracy < 0) this.sorry(SORRY.noFix);
      else use(place(position, this.timeOf(position)));
    }, (error) => {
      if (turn !== this.turn) return;
      this.sorry(/denied|permission|provider/i.test(error?.message ?? '') ? SORRY.noPermission : SORRY.noFix);
      clearTimeout(this.again);
      failed();
    }];
  }

  /** An iPhone may answer first with the last position it had, however old. */
  private timeOf({ coords: { latitude, longitude, accuracy } }: Position): number {
    const what = [latitude, longitude, accuracy].join(), at = this.first && what === this.last.what ? this.last.at : Date.now();
    this.first = false;
    this.last = { what, at };
    return at;
  }

  private tell(p: Place): void {
    this.trouble = 0;
    const height = inside(p.e, p.n) ? this.height(p) : Promise.resolve(p.height);
    // In the order they came, whichever has its height first.
    this.order = this.order.then(() => height).then((height) => {
      this.held.push(writeFix(p, height));
      if (this.held.length >= this.together) this.pass();
      this.seen(p, height);
    }).catch((error) => { console.log('position', String(error)); });
  }

  private pass(): void {
    if (!this.held.length) return;
    const fixes = new Writer();
    for (const fix of this.held.splice(0)) fixes.put(fix);
    this.radio.send(TELL.fix, fixes.done());
  }

  private sorry(why: number): void {
    this.pass();
    if (why !== this.trouble) this.radio.send(TELL.sorry, new Writer().u8(ASK.where).u8(why).done());
    this.trouble = why;
  }
}
