import { fromBase64, toBase64, Writer, type Reader } from '../../common/phone/bytes.ts';
import { distance, fromNztm, inside } from '../../common/phone/geo.ts';
import { writeGpx, type Fix } from '../../common/phone/gpx.ts';
import { WALK } from '../../common/phone/messages.ts';
import { plain } from '../../common/phone/plain.ts';
import type { Store } from '../../common/phone/store.ts';
import type { Place } from '../../common/phone/where.ts';
import { readPoints, writePoint, writeWalk, type Point, type RecordedWalk } from './fixes.ts';
import { walkName } from './walkName.ts';

/** `chunks` are the full ones, and `size` the characters they take. While it is recorded, an open one follows them. */
interface Held extends RecordedWalk { chunks: number; size: number }
interface Kept { now: Held | null; walks: Held[] }

const BUDGET = 250000;
const CHUNK_BYTES = 1500;
const OWN_SIZE = 200;       // characters of a walk's own entry
const SPARES = 8000;        // characters from which a walk can spare half: over 1,000 points
const LONG_WALK = 25000;    // characters
const SAVE_EVERY_S = 60;
const POOR_M = 50;
const APART_M = 5;          // or as far as the fixes are good to
const STILL_S = 60;         // a rest is a point this often, all in one place
const LATE_S = 60;          // older than that is a clock put right, not a late fix
const FRESH_S = 90, AWAY_S = 120, LOST_S = 600;
const FASTEST_MS = 6, BELIEVED = 3;
const CLIMB_STEP_M = 8;      // as track.c

/** The lines of recorded walks, from the fixes this script sees. The watch says when one starts and ends (WALK). */
export class Walks {
  private readonly store: Store;
  private readonly kept: Kept;
  private recording = false;
  private open: Writer | null = null;  // null until this script has taken up the walk
  private last: Point | null = null;
  private saved = 0;
  private starts = true;               // the next point starts a new line
  private patience = LOST_S;
  private strange = 0;
  private resting = false;
  private seen: Point | null = null;

  constructor(store: Store) {
    this.store = store;
    this.kept = store.get<Kept>('walks') ?? { now: null, walks: [] };
  }

  told(body: Reader): void {
    const state = body.u8(), started = body.u32();
    const figures = { metres: body.u32(), seconds: body.u32(), climb: body.u16(), descent: body.u16() };
    const over = state === WALK.ended || state === WALK.discarded;
    if (this.kept.walks.some((w) => w.started === started)) return;
    if (this.kept.now && this.kept.now.started !== started) {
      if (over) return this.add({ started, name: walkName([], started, this.names()), ...figures, chunks: 0, size: OWN_SIZE }, state);
      // The watch has forgotten that one.
      this.end(measure(this.points(this.kept.now)));
    }
    if (!this.kept.now) {
      if (state === WALK.discarded) return;
      this.kept.now = { started, name: '', ...figures, chunks: 0, size: OWN_SIZE };
      this.saveList();
      this.start(null);
      if (state === WALK.on && this.seen && Math.abs(Date.now() / 1000 - this.seen.time) < FRESH_S) {
        this.put(this.seen);
        this.starts = false;
      }
    } else if (!this.open) this.takeUp(this.kept.now);
    this.recording = state === WALK.on;
    if (state === WALK.ended) this.end(figures);
    else if (state === WALK.discarded) {
      this.drop(this.kept.now);
      this.kept.now = null;
      this.saveList();
    } else if (state === WALK.paused) {
      this.starts = true;
      this.save();
    }
  }

  saw(p: Place, height: number | null): void {
    if (p.accuracy > POOR_M || !inside(p.e, p.n)) return;
    const point = { time: p.time, e: p.e, n: p.n, height: height === null ? null : Math.round(height), starts: false };
    this.seen = { ...point, starts: true };
    if (!this.recording) return;
    const { last } = this;
    if (last) {
      const since = p.time - last.time, far = distance([last.e, last.n], [p.e, p.n]);
      if (since <= 0 && since > -LATE_S) return;
      if (since < 0 || since > this.patience) this.starts = true;
      // Too far to have walked: an error, unless it keeps on.
      if (!this.starts && far > FASTEST_MS * since + p.accuracy + POOR_M) {
        if (++this.strange < BELIEVED) return;
        this.starts = true;
      }
      // Less than that is noise, and more of it is when we have been still.
      if (!this.starts && far < Math.max(APART_M, p.accuracy) * (this.resting ? 2 : 1)) {
        this.strange = 0;
        if (since < STILL_S) return;
        this.resting = true;
        point.e = last.e;
        point.n = last.n;
        point.height = last.height;
      } else this.resting = false;
    }
    point.starts = this.starts;
    this.put(point);
    this.starts = false;
    this.strange = 0;
    this.patience = LOST_S;
    if (Math.abs(point.time - this.saved) >= SAVE_EVERY_S) this.save();
  }

  /** Those that have ended, the newest first. */
  all(): RecordedWalk[] {
    return this.kept.walks.map(({ started, name, metres, seconds, climb, descent, given }) => ({ started, name, metres, seconds, climb, descent, given }));
  }

  /** One that has ended, for Bushline. Null if it has no line. */
  bytes(started: number): Uint8Array | null {
    const walk = this.kept.walks.filter((w) => w.started === started)[0], points = walk ? this.points(walk) : [];
    return points.length > 1 ? writeWalk(walk, points) : null;
  }

  /** Bushline has this one, or none of them any more. */
  give(started: number | null): void {
    for (const walk of this.kept.walks) if (started === null || walk.started === started) walk.given = started !== null;
    this.saveList();
  }

  /** Its fixes in order, and the indexes that start a new line after a pause. Null if we have none. Also of the walk now being recorded. */
  line(started: number): { fixes: Fix[]; breaks: number[] } | null {
    const walk = this.find(started), points = walk ? this.points(walk) : [];
    if (!points.length) return null;
    const breaks: number[] = [];
    points.forEach((p, i) => { if (i && p.starts) breaks.push(i); });
    return { fixes: points.map((p) => ({ at: fromNztm([p.e, p.n]), height: p.height, time: p.time * 1000 })), breaks };
  }

  gpx(started: number): string | null {
    const line = this.line(started);
    return line && writeGpx(this.find(started)!.name || 'Walk', line.fixes, line.breaks);
  }

  rename(started: number, name: string): void {
    const walk = this.find(started), words = plain(name);
    if (!walk || !words) return;
    walk.name = words;
    this.saveList();
  }

  /** Not of the walk being recorded: that is ended on the watch. */
  remove(started: number): void {
    const { walks } = this.kept, at = walks.map((w) => w.started).indexOf(started);
    if (at < 0) return;
    this.drop(walks[at]);
    walks.splice(at, 1);
    this.saveList();
  }

  private find(started: number): Held | undefined {
    const { now, walks } = this.kept;
    return now?.started === started ? now : walks.filter((w) => w.started === started)[0];
  }

  private names(): string[] { return this.kept.walks.map((w) => w.name); }
  private saveList(): void { this.store.set('walks', this.kept); }

  private start(last: Point | null): void {
    this.open = new Writer();
    this.last = last;
    this.saved = last ? last.time : 0;
    this.starts = true;
    this.strange = 0;
    this.resting = false;
    this.patience = LOST_S;
  }

  /** Goes on with a walk that an earlier run of this script was keeping. */
  private takeUp(now: Held): void {
    const points = this.points(now), open = this.chunk(now, now.chunks);
    this.start(points.length ? points[points.length - 1] : null);
    if (open) this.open!.put(open);
    this.starts = !points.length;
    this.patience = AWAY_S;
  }

  private end(figures: Omit<RecordedWalk, 'started' | 'name'>): void {
    const now = this.kept.now!;
    this.recording = false;
    if (!this.open) this.takeUp(now);
    this.close();
    const line = this.points(now).map((p): [number, number] => [p.e, p.n]);
    this.open = null;
    this.kept.now = null;
    this.add({ ...now, ...figures, name: now.name || walkName(line, now.started, this.names()) }, WALK.ended);
  }

  private add(walk: Held, state: number): void {
    if (state === WALK.discarded) return;
    this.kept.walks.push(walk);
    this.kept.walks.sort((a, b) => b.started - a.started);
    this.saveList();
  }

  private put(p: Point): void {
    if (isFull(this.open!, p, this.last)) this.close();
    writePoint(this.open!, p, this.open!.length ? this.last : null);
    this.last = p;
  }

  /** Writes the open chunk. Its length in characters, or 0 if the phone would not take it: it is then tried again. */
  private save(): number {
    const { now } = this.kept;
    if (!now || !this.open!.length) return 0;
    this.saved = this.last!.time;
    for (;;) {
      const text = toBase64(this.open!.done());
      if (this.spent() + text.length <= BUDGET || !this.makeRoom(now)) return this.store.set(key(now, now.chunks), text) ? text.length : 0;
    }
  }

  private close(): void {
    const { now } = this.kept, size = this.save();
    if (!now || !size) return;
    now.size += size;
    now.chunks++;
    this.open = new Writer();
    this.saveList();
  }

  private spent(walks = this.kept.walks): number {
    const { now } = this.kept;
    return walks.reduce((sum, w) => sum + w.size, now ? now.size : 0);
  }

  /** What it costs the walks that only we have to record a long one more: nothing yet, detail, or the oldest of them. */
  cost(): '' | 'detail' | 'oldest' {
    const ours = this.kept.walks.filter((w) => !w.given);
    const free = BUDGET - this.spent(ours), spare = ours.reduce((sum, w) => sum + Math.max(0, w.size - SPARES), 0);
    return free > 2 * LONG_WALK ? '' : free + spare > LONG_WALK ? 'detail' : 'oldest';
  }

  /**
   * What Bushline has goes first, the oldest of it. Then the largest walk loses every second point,
   * the oldest of those as large, and the one being recorded only after all others. The oldest goes
   * when none has any to spare.
   */
  private makeRoom(now: Held): boolean {
    const { walks } = this.kept, given = walks.filter((w) => w.given), oldest = (given.length ? given : walks).slice(-1)[0];
    const large = walks.concat().sort((a, b) => b.size - a.size || a.started - b.started).concat([now]);
    if (!given.length && large.some((walk) => walk.size > SPARES && this.thin(walk))) return true;
    if (oldest) this.remove(oldest.started);
    return !!oldest;
  }

  /** But no end of a line. False if that would make it no smaller. */
  private thin(walk: Held): boolean {
    const { chunks, size } = walk, all = this.points(walk), packed: Writer[] = [];
    let to = new Writer(), last: Point | null = null;
    all.forEach((p, i) => {
      if (i % 2 && !p.starts && all[i + 1] && !all[i + 1].starts) return;
      if (isFull(to, p, last)) {
        packed.push(to);
        to = new Writer();
      }
      writePoint(to, p, to.length ? last : null);
      last = p;
    });
    const isOpen = walk === this.kept.now, texts = (isOpen ? packed : packed.concat([to])).map((chunk) => toBase64(chunk.done()));
    const less = texts.reduce((sum, text) => sum + text.length, OWN_SIZE);
    if (less >= size) return false;
    texts.forEach((text, i) => { this.store.set(key(walk, i), text); });
    walk.chunks = texts.length;
    walk.size = less;
    this.saveList();
    for (let i = walk.chunks; i <= chunks; i++) this.store.remove(key(walk, i));
    if (isOpen) this.open = to;
    return true;
  }

  private drop(walk: Held): void {
    for (let i = 0; i <= walk.chunks; i++) this.store.remove(key(walk, i));
  }

  private chunk(walk: Held, i: number): Uint8Array | null {
    try {
      return fromBase64(this.store.get<string>(key(walk, i)) ?? '');
    } catch {
      return null;
    }
  }

  private points(walk: Held): Point[] {
    const all: Point[] = [];
    let lost = false;
    for (let i = 0; i <= walk.chunks; i++) {
      const open = walk === this.kept.now && this.open && i === walk.chunks;
      const points = readPoints(open ? this.open!.done() : this.chunk(walk, i) ?? new Uint8Array(0));
      if (lost && points.length) points[0].starts = true;
      lost = !points.length;
      for (const p of points) all.push(p);
    }
    return all;
  }
}

/** Whether a point starts another chunk. */
const isFull = (chunk: Writer, p: Point, last: Point | null) => chunk.length >= CHUNK_BYTES || (last !== null && p.time < last.time);

const key = (walk: Held, chunk: number) => `walk/${walk.started}/${chunk}`;

/** For a walk whose figures the watch has lost. */
function measure(points: Point[]): Omit<RecordedWalk, 'started' | 'name'> {
  let metres = 0, seconds = 0, climb = 0, descent = 0, height: number | null = null;
  points.forEach((p, i) => {
    if (i && !p.starts) {
      metres += distance([points[i - 1].e, points[i - 1].n], [p.e, p.n]);
      if (p.e !== points[i - 1].e || p.n !== points[i - 1].n) seconds += p.time - points[i - 1].time;
    } else height = null;
    if (p.height === null) return;
    const rise = height === null ? 0 : p.height - height;
    if (height !== null && Math.abs(rise) < CLIMB_STEP_M) return;
    if (rise > 0) climb += rise;
    else descent -= rise;
    height = p.height;
  });
  return { metres: Math.round(metres), seconds, climb, descent };
}
