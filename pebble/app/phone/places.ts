import { Alerts } from '../../common/phone/alerts.ts';
import { Writer, utf8, type Reader } from '../../common/phone/bytes.ts';
import { distance, type EN } from '../../common/phone/geo.ts';
import { ASK, KIND, LIST, PLACE, SORRY, TELL } from '../../common/phone/messages.ts';
import type { Radio } from '../../common/phone/radio.ts';
import type { Store } from '../../common/phone/store.ts';
import { facilities } from './facilities.ts';
import { sift } from './notices.ts';
import data from './places.json' with { type: 'json' };
import type { Routes } from './routes.ts';
import { writeRow, type Row } from './row.ts';
import { readName, search, type Name } from './search.ts';
import { brief, figures, hard, hours, inFull, isPiece, shape, times } from './walkWords.ts';

const DAY_MS = 86400000;
const MOST = 24;
const TEXT_LEAST = 200;  // of an alert, for its text to be worth sending
const STAY = { bookable: 1, closed: 2, notDoc: 4 }, WALK = { noDogs: 1, dogsMaybe: 4 };

type Stay = [id: number, kind: number, e: number, n: number, height: number, name: string, category: string, room: number, flags: number, mask: number];
type Walk = [id: number, e: number, n: number, name: string, time: string, distance: string, difficulty: string, flags: number, offset: number, length: number, metres: number, rivers: string, tides: string, endE: number, endN: number];
const guide = data as unknown as { facilities: string[]; stays: Stay[]; walks: Walk[] };

/** What the guide has of a place. `kindly` is what sort of place it is, and `notes` are DOC's words on its rivers and tides. A walk has an `end` if that is not its start. */
interface Entry { row: Row; kindly: string; figures: [label: string, figure: string][]; notes: Notice[]; facts: string[]; doc: boolean; end?: EN }
interface Notice { heading: string; text: string }

function stay([id, kind, e, n, height, name, category, room, flags, mask]: Stay): Entry {
  const doc = !(flags & STAY.notDoc), camp = kind === KIND.campsite;
  const word = camp ? 'campsite' : kind === KIND.shelter || /shelter/i.test(name) ? 'shelter' : /\bbiv/i.test(name) ? 'bivvy' : 'hut';
  const sort = category.split('/')[0].replace('Alpine', 'alpine');
  const kindly = sort ? `${sort} ${word}` : word[0].toUpperCase() + word.slice(1);
  const has = facilities(guide.facilities.filter((_, i) => mask >>> i & 1));
  const row: Row = {
    id, kind, e, n, height: height < 0 ? null : height, name,
    flags: (flags & STAY.bookable ? PLACE.bookable : 0) | (flags & STAY.closed ? PLACE.closed : 0) | (doc ? 0 : PLACE.notDoc),
    note: room > 0 ? `${room} ${camp ? 'site' : 'bunk'}${room > 1 ? 's' : ''}` : sort && !doc ? kindly : '',
  };
  const shown: Entry['figures'] = [];
  if (room > 0) shown.push([camp ? 'sites' : 'bunks', String(room)]);
  if (height >= 0) shown.push(['height', altitude(height)]);
  return { row, kindly, figures: shown, notes: [], facts: has ? [has] : [], doc };
}

function walk([id, e, n, name, told, fullFar, difficulty, flags, , length, metres, rivers, tides, endE, endN]: Walk): Entry {
  const fullTime = hours(told), time = brief(fullTime), far = brief(fullFar);
  const end: EN | undefined = endE ? [endE, endN] : undefined, piece = isPiece(fullTime, fullFar, metres, end ? distance([e, n], end) : 0);
  const row: Row = { id, kind: KIND.walk, e, n, height: null, name, flags: length && !piece ? PLACE.line : 0, note: times(time, far) };
  const kindly = shape(time, far) + hard(difficulty);
  const dogs = flags & WALK.noDogs ? ['No dogs'] : flags & WALK.dogsMaybe ? ['Dogs on a lead or with a permit'] : [];
  const notes = [{ heading: 'Rivers', text: rivers }, { heading: 'Tides', text: tides }].filter(({ text }) => text);
  return { row, kindly, figures: figures(time, far), notes, facts: inFull(fullTime, fullFar).concat(dogs), doc: true, end };
}

/** As common/c/words.c has it: to 10 m from 100 m up. */
function altitude(metres: number): string {
  const m = metres < 100 ? metres : Math.round(metres / 10) * 10;
  return (m < 1000 ? String(m) : `${Math.floor(m / 1000)},${('00' + m % 1000).slice(-3)}`) + ' m';
}

/** Answers LIST and CARD from places.json and the live alerts, which are never waited for: an answer they change is sent again. */
export class Places {
  private readonly radio: Radio;
  private readonly routes: Routes;
  private readonly alerts: Alerts;
  private readonly now: () => number;
  private readonly names: { [name: string]: Name } = {};
  /** The number of the last question of each type. */
  private readonly asked: { [type: number]: number } = {};

  constructor(radio: Radio, store: Store, routes: Routes, now: () => number = Date.now) {
    this.radio = radio;
    this.routes = routes;
    this.now = now;
    this.alerts = new Alerts(ORIGIN + '/v1/live/doc-alerts.json', store, now);
  }

  async list(body: Reader): Promise<void> {
    const what = body.u8(), e = body.i32(), n = body.i32(), words = body.left ? body.str8() : '';
    await this.answer(ASK.list, TELL.list, () => {
      const to = new Writer().u8(what);
      for (const row of this.rows(what, e, n, words)) {
        const bytes = writeRow(new Writer(), this.current(row)).done();
        if (to.length + bytes.length > this.radio.most) break;
        to.put(bytes);
      }
      return to.done();
    });
  }

  async card(body: Reader): Promise<void> {
    const id = body.u32(), found = find(id);
    if (found) await this.answer(ASK.card, TELL.card, () => this.write(found));
    else this.radio.send(TELL.sorry, new Writer().u8(ASK.card).u8(SORRY.gone).done());
  }

  private async answer(ask: number, type: number, write: () => Uint8Array): Promise<void> {
    const mine = this.asked[ask] = (this.asked[ask] ?? 0) + 1, first = write();
    this.radio.send(type, first);
    if (!await this.alerts.refresh() || this.asked[ask] !== mine) return;
    const again = write();
    if (again.join() !== first.join()) this.radio.send(type, again);
  }

  private rows(what: number, e: number, n: number, words: string): Row[] {
    if (what === LIST.yours) return this.routes.rows(e === 1);
    const away = (row: Row) => row.e ? distance([e, n], [row.e, row.n]) : 0;
    // A walk can be turned round, so it is as near as the nearer of its ends.
    const nearer = ({ row, end }: Entry): Row => (e && end && distance([e, n], end) < away(row) ? { ...row, e: end[0], n: end[1], flags: row.flags | PLACE.end } : row);
    if (what === LIST.search) {
      const all = [...this.routes.rows(), ...stays().map((s) => s.row), ...walks().map(nearer)];
      return search(words, all, (row) => this.names[row.name] ?? (this.names[row.name] = readName(row.name)), away).slice(0, MOST);
    }
    return (what === LIST.walks ? walks() : stays()).map(nearer).map((row) => ({ row, far: away(row) })).sort((a, b) => a.far - b.far).slice(0, MOST).map((r) => r.row);
  }

  /** What a list says of a stop of a route: PLACE.closed and PLACE.alert, as last heard. The place's card says when that was. */
  flags(id: number): number {
    const place = find(id);
    return place ? this.current(place.row).flags & (PLACE.closed | PLACE.alert) : 0;
  }

  /** With the live alerts' word on it. */
  private current(row: Row): Row {
    const { alerts, closed } = sift(row.name, this.alerts.at(row.id));
    return alerts.length ? { ...row, flags: row.flags | PLACE.alert | (closed ? PLACE.closed : 0) } : row;
  }

  private write({ row, kindly, figures, notes, facts, doc }: Entry): Uint8Array {
    const { alerts, grave } = sift(row.name, this.alerts.at(row.id));
    const to = writeRow(new Writer(), { ...this.current(row), note: kindly });
    to.u8(figures.length);
    for (const [label, figure] of figures) to.str8(label).str8(figure);

    const age = doc ? this.age() : '';
    const notices = alerts.map((a): Notice => ({ heading: a.heading, text: a.text + (a.since ? `\n\nSince ${a.since}.` : '') }));
    notices.splice(grave, 0, ...notes);
    let room = this.radio.most - to.length - 100 - utf8(facts.join('')).length - notices.reduce((sum, a) => sum + utf8(a.heading).length + 3, 0);
    to.u8(notices.length + (age ? 1 : 0)).u8(grave).u8(notes.length);
    for (const { heading, text } of notices) {
      const kept = short(text, room);
      room -= kept.length;
      to.str8(heading).u16(kept.length).put(kept);
    }
    if (age) to.str8(age).u16(0);

    to.u8(facts.length);
    for (const fact of facts) to.str8(fact);
    return to.done();
  }

  /** What to say of alerts that may have changed since, or ''. */
  private age(): string {
    const { checkedAt } = this.alerts;
    if (checkedAt === null) return 'Alerts not checked yet';
    const days = Math.floor((this.now() - checkedAt) / DAY_MS);
    return days < 1 ? '' : `Alerts checked ${days === 1 ? 'yesterday' : days + ' days ago'}`;
  }
}

/** Whole words of a text, in at most `room` bytes. */
function short(text: string, room: number): Uint8Array {
  let bytes = utf8(text);
  if (bytes.length <= room) return bytes;
  if (room < TEXT_LEAST) return new Uint8Array(0);
  while (bytes.length > room) {
    text = text.slice(0, Math.max(0, Math.min(text.length - 20, room))).replace(/\s*\S*$/, '');
    bytes = utf8(text + ' ...');
  }
  return bytes;
}

// The guide is read once it is wanted, for the script starts with the app each time.
let allStays: Entry[] | null = null, allWalks: Entry[] | null = null;
const stays = () => allStays ?? (allStays = guide.stays.map(stay));
const walks = () => allWalks ?? (allWalks = guide.walks.map(walk));
const find = (id: number) => stays().find((p) => p.row.id === id) ?? walks().find((p) => p.row.id === id);
