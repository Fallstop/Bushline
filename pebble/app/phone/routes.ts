import { crc32, fromBase64, Reader, toBase64, Writer } from '../../common/phone/bytes.ts';
import type { Files } from '../../common/phone/files.ts';
import { distance, inside, toNztm, type EN } from '../../common/phone/geo.ts';
import { readGpx } from '../../common/phone/gpx.ts';
import { HttpError } from '../../common/phone/http.ts';
import { ASK, KIND, PLACE, ROUTE, SORRY, TELL } from '../../common/phone/messages.ts';
import { lineOf } from '../../common/phone/network.ts';
import { plain, shorten } from '../../common/phone/plain.ts';
import type { Radio } from '../../common/phone/radio.ts';
import { decode, encodeSimplified, lengthOf, minutesFor, renamed, WAYPOINT, type Route } from '../../common/phone/route.ts';
import type { Store } from '../../common/phone/store.ts';
import { describe, PATIENCE_MS, reversed, settled, smoothed, STOP_NAME, type Line } from './lines.ts';
import places from './places.json' with { type: 'json' };
import type { Row } from './row.ts';
import { pointAlong, stayAt, stayOf, type Spot } from './stops.ts';
import type { Walks } from './walks.ts';
import { signMinutes } from './walkWords.ts';
import { distanceWords, elapsedWords, walkWords } from './words.ts';

const FURTHEST_M = 40000;       // straight, for a way over the tracks
const THERE_M = 100;
const FILE_GATE_M = 8, FIX_GATE_M = 15;
const COARSEST_M = 30;          // any more and the line would be out of sight of the track
const PACE_AFTER_M = 500, PACE_AFTER_S = 600, FASTEST = 0.6;  // as day.c and follow.c have them
const ROOM = 100000;            // characters of localStorage for all of them
const INDEX = 'routes';
const CLOSED = 0x80, ALERT = 0x40, ASIDE = 0x20;  // with the kind of a stop
const ASIDE_M = 100;            // off the line, for a stop to be a turn-off
const DAY = /^(.*), (\w+ \d+ \w+(?:, \d\d:\d\d)?)$/;  // as walkName ends one

/** `given`: Bushline has it in its Library. */
export interface OwnRoute { id: number; name: string; metres: number; climb: number; minutes: number; given?: boolean }
type GuideWalk = [id: number, e: number, n: number, name: string, time: string, distance: string, difficulty: string, flags: number, offset: number, length: number];
interface Kept extends OwnRoute { e: number; n: number; size: number }

/** Why there is no route, as a SORRY tells it. */
class Sorry extends Error {
  readonly why: number;
  constructor(why: number) {
    super('No route');
    this.why = why;
  }
}

/** Answers ROUTE, and keeps the wearer's own routes. */
export class Routes {
  private readonly radio: Radio;
  private readonly files: Files;
  private readonly store: Store;
  private readonly walks: Walks;
  private readonly flags: (id: number) => number;
  private asked = 0;

  /** `flags` are PLACE.closed and PLACE.alert of a hut, campsite or shelter, as far as is known. */
  constructor(radio: Radio, files: Files, store: Store, walks: Walks, flags: (id: number) => number) {
    this.radio = radio;
    this.files = files;
    this.store = store;
    this.walks = walks;
    this.flags = flags;
  }

  async ask(body: Reader): Promise<void> {
    const from = body.u8(), id = body.u32(), mine = ++this.asked;
    let type: number = TELL.route, answer: Uint8Array;
    try {
      answer = new Writer().u8(from).u32(id).put(this.warned(await this.find(from, id, body))).done();
    } catch (error) {
      const why = error instanceof Sorry ? error.why : error instanceof HttpError ? SORRY.noNetwork : SORRY.noWay;
      type = TELL.sorry;
      answer = new Writer().u8(ASK.route).u8(why).done();
    }
    // The watch waits only for the last one it asked for.
    if (mine === this.asked) this.radio.send(type, answer);
  }

  private find(from: number, id: number, body: Reader): Promise<Uint8Array> {
    if (from === ROUTE.walk) return this.guideWalk(id);
    if (from === ROUTE.tracks) return this.overTracks([body.i32(), body.i32()], [body.i32(), body.i32()], body.str8());
    if (from === ROUTE.back) return this.wayBack(id);
    if (from === ROUTE.recorded) return this.recorded(id);
    return this.kept(id);
  }

  /** The same route, with what there is to warn of at its stops, and which of them lie off it. */
  private warned(route: Uint8Array): Uint8Array {
    const { points, metres } = decode(route), scale = lengthOf(points) / metres;
    const out = new Uint8Array(route), read = new Reader(out), skip = (bytes: number) => { read.at += bytes; };
    skip(3 + out[2] + 19);
    for (let numbers = 2 * read.u16(); numbers; ) if (read.u8() < 128) numbers--;
    skip(2 * read.u8());
    for (let stops = read.u8(); stops; stops--) {
      const along = read.u32(), at = read.at, kind = read.u8(), id = read.u32(), flags = this.flags(id), stay = stayOf(id);
      const aside = stay && stops > 1 && distance(stay.at, pointAlong(points, along * scale)) > ASIDE_M;
      out[at] = kind | (flags & PLACE.closed ? CLOSED : 0) | (flags & PLACE.alert ? ALERT : 0) | (aside ? ASIDE : 0);
      skip(read.u8());
    }
    return out;
  }

  /** With DOC's time where that is longer than ours: nobody should be told less than the sign does. */
  private async guideWalk(id: number): Promise<Uint8Array> {
    const walk = (places.walks as unknown as GuideWalk[]).filter((row) => row[0] === id)[0];
    if (!walk || !walk[9]) throw new Sorry(SORRY.gone);
    const route = new Uint8Array(await this.files.walk(places.walksFile, walk[8], walk[9]));
    const told = new DataView(route.buffer, 3 + route[2]), minutes = signMinutes(walk[4], walk[5], told.getUint32(0, true), (route[1] & 2) > 0);
    if (minutes > told.getUint16(8, true)) told.setUint16(8, Math.round(minutes), true);
    return route;
  }

  private async overTracks(from: EN, to: EN, name: string): Promise<Uint8Array> {
    if (distance(from, to) > FURTHEST_M) throw new Sorry(SORRY.far);
    const walk = await (await this.files.network()).routeBetween(from, to);
    if (!walk.followed) throw new Sorry(distance(from, to) < THERE_M ? SORRY.there : SORRY.noWay);
    const { points, marks } = lineOf(walk.runs), stay = stayAt(to);
    const route = await this.describe({ points, heights: points.map(() => null), breaks: [] }, { name: name || 'Route', marks, finish: name || undefined });
    // The map and the guide do not always call a hut the same, and it is this name that was asked for.
    const last = route.stops[route.stops.length - 1];
    if (stay && name && last.id === stay.id) last.name = shorten(name, STOP_NAME);
    return encodeSimplified(route);
  }

  /** At the walker's own pace: Daylight, too, reckons the way home by the time it took to get here. */
  private async wayBack(started: number): Promise<Uint8Array> {
    const line = reversed(this.walked(started));
    const route = await this.describe(smoothed(line), { name: 'Way back', metres: lengthOf(line.points) });
    return encodeSimplified({ ...route, minutes: route.minutes * this.pace(started, route) });
  }

  /** How many times the usual time the way here took, without the rests and the gaps, or 1 while that is too short to tell. */
  private pace(started: number, { metres, climb, descent }: Route): number {
    const { fixes, breaks } = this.walks.line(started)!, points = fixes.map((fix) => toNztm(fix.at));
    let walked = 0, seconds = 0;
    for (let i = 1; i < fixes.length; i++) {
      if (breaks.indexOf(i) >= 0) continue;
      const far = distance(points[i - 1], points[i]), took = (fixes[i].time! - fixes[i - 1].time!) / 1000;
      walked += far;
      seconds += far * 6 >= took ? took : far;  // geo_walking
    }
    if (walked < PACE_AFTER_M || seconds < PACE_AFTER_S) return 1;
    return Math.max(FASTEST, seconds / 60 / (minutesFor(metres, descent, climb) * Math.min(1, walked / metres)));
  }

  private async recorded(started: number): Promise<Uint8Array> {
    const walk = this.walks.all().filter((one) => one.started === started)[0];
    return encodeSimplified(await this.describe(smoothed(this.walked(started)), { name: walk ? walk.name : 'Walk', metres: walk?.metres, loops: true }));
  }

  private walked(started: number): Line {
    const line = this.walks.line(started);
    if (!line) throw new Sorry(SORRY.gone);
    const { fixes, breaks } = line;
    return settled({ points: fixes.map((fix) => toNztm(fix.at)), heights: fixes.map((fix) => fix.height), breaks }, FIX_GATE_M);
  }

  private describe(line: Line, told: Parameters<typeof describe>[2], patience?: number): Promise<Route> {
    return describe(line, () => this.files.heights(), told, patience);
  }

  private async kept(id: number): Promise<Uint8Array> {
    const route = this.bytes(id);
    if (!route) throw new Sorry(SORRY.gone);
    return route;
  }

  private index(): Kept[] { return this.store.get<Kept[]>(INDEX) ?? []; }

  /** Your own routes and then your recorded walks, for LIST: all, or the `rest` that Bushline has not got. */
  rows(rest = false): Row[] {
    const line = { flags: PLACE.line, height: null }, wanted = ({ given }: { given?: boolean }) => !rest || !given;
    return this.index().filter(wanted)
      .map((route): Row => ({ ...line, id: route.id, kind: KIND.route, e: route.e, n: route.n, name: route.name, note: `${distanceWords(route.metres)}, ${walkWords(route.minutes)}` }))
      .concat(this.walks.all().filter(wanted).map((walk) => {
        // A long name is cut, and the day is what tells two walks from one hut apart.
        const [, name, day] = DAY.exec(walk.name) ?? [, walk.name, ''];
        const figures = [day, distanceWords(walk.metres), elapsedWords(walk.seconds)].filter((words) => words);
        const note = figures.slice(0, day!.indexOf(':') < 0 ? 3 : 2).join(', ');  // no room for more
        return { ...line, id: walk.started, kind: KIND.recorded, e: 0, n: 0, name: name!, note };
      }));
  }

  own(): OwnRoute[] {
    return this.index().map(({ e, n, size, ...route }) => route);
  }

  bytes(id: number): Uint8Array | null {
    const blob = this.store.get<string>('route/' + id);
    return blob ? fromBase64(blob) : null;
  }

  /** Bushline has this one, or none of them any more. */
  give(id: number | null): void {
    const index = this.index();
    for (const route of index) if (id === null || route.id === id) route.given = id !== null;
    this.store.set(INDEX, index);
  }

  /** Adds what a GPX file holds. Throws an Error worded for the wearer if there is nothing to follow in it. */
  async add(gpx: string): Promise<OwnRoute[]> {
    const file = readGpx(gpx);
    if (!file.lines.length) throw new Error('This GPX file has places but no route to follow');
    const lines = file.lines.map(({ name, points, breaks }) => ({
      name, line: settled({ points: points.map((p) => toNztm(p.at)), heights: points.map((p) => p.height), breaks }, FILE_GATE_M),
    })).filter(({ line }) => line.points.every(([e, n]) => inside(e, n)));
    if (!lines.length) throw new Error('This route is not in New Zealand');

    const waypoints = file.places.filter((place) => place.name)
      .map((place): Spot => ({ kind: WAYPOINT, id: 0, name: place.name, at: toNztm(place.at) }));
    const added: { route: Kept; blob: string }[] = [], names: string[] = [], asked = Date.now();
    for (const { name, line } of lines) {
      const called = unused(name || file.name || 'Route', names);
      const metres = lengthOf(line.points);
      if (metres < 2 * FILE_GATE_M) continue;
      // One too long for the watch is told of before the wait for its heights.
      encodeSimplified({ name: called, metres, climb: 0, descent: 0, minutes: 0, loop: false, points: line.points, heights: [], stops: [], marks: [] }, COARSEST_M);
      const route = await this.describe(line, { name: called, waypoints, loops: true }, Math.max(0, asked + PATIENCE_MS - Date.now()));
      const bytes = encodeSimplified(route, COARSEST_M), blob = toBase64(bytes), [e, n] = line.points[0];
      names.push(called);
      added.push({ blob, route: {
        id: crc32(bytes), name: called, metres: Math.round(route.metres), climb: Math.round(route.climb), minutes: Math.round(route.minutes),
        e: Math.round(e), n: Math.round(n), size: blob.length,
      } });
    }
    if (!added.length) throw new Error('The routes in this GPX file go nowhere');
    this.keep(added);
    return added.map(({ route: { id, name, metres, climb, minutes } }) => ({ id, name, metres, climb, minutes }));
  }

  /** All of them or none. What Bushline has makes room for them, the oldest first. */
  private keep(added: { route: Kept; blob: string }[]): void {
    const ids = added.map(({ route }) => route.id), known = this.index().map((route) => route.id);
    let index = added.map(({ route }) => route).concat(this.index().filter((route) => ids.indexOf(route.id) < 0));
    const over = () => index.reduce((sum, route) => sum + route.size, 0) > ROOM;
    for (const route of index.filter((one) => one.given).reverse()) if (over()) index = index.filter((one) => one !== route);
    if (!over() && added.every(({ route, blob }) => this.store.set('route/' + route.id, blob)) && this.store.set(INDEX, index)) {
      for (const id of known) if (!index.some((route) => route.id === id)) this.store.remove('route/' + id);
      return;
    }
    for (const id of ids) if (known.indexOf(id) < 0) this.store.remove('route/' + id);
    throw new Error('There is no room for this. Remove a route first');
  }

  rename(id: number, name: string): void {
    const index = this.index(), route = index.filter((one) => one.id === id)[0], blob = this.store.get<string>('route/' + id);
    const called = plain(name);
    if (!route || !blob || !called) return;
    const next = toBase64(renamed(fromBase64(blob), called));
    route.name = called;
    route.size = next.length;
    if (this.store.set('route/' + id, next)) this.store.set(INDEX, index);
  }

  remove(id: number): void {
    this.store.set(INDEX, this.index().filter((route) => route.id !== id));
    this.store.remove('route/' + id);
  }
}

function unused(name: string, names: string[]): string {
  let called = name;
  for (let n = 2; names.indexOf(called) >= 0; n++) called = `${name} ${n}`;
  return called;
}
