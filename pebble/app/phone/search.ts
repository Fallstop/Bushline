/** Finds places by name as a dictation engine writes them: accents lost, words split, joined or misheard. */

const KINDS = ['hut', 'bivvy', 'shelter', 'campsite', 'track', 'walk', 'route', 'loop'];
const SAME: { [word: string]: string } = {
  mt: 'mount', mts: 'mountains', st: 'saint', huts: 'hut', biv: 'bivvy', bivy: 'bivvy', bivi: 'bivvy', bivouac: 'bivvy',
  camp: 'campsite', camping: 'campsite', campground: 'campsite', campsites: 'campsite', tracks: 'track', trail: 'track', path: 'track',
  walkway: 'walk', walks: 'walk', walking: 'walk', routes: 'route', circuit: 'loop',
  one: '1', two: '2', three: '3', four: '4', five: '5', six: '6', seven: '7', eight: '8', nine: '9', ten: '10', eleven: '11', twelve: '12',
};
const SKIP = ['the', 'a', 'an', 'of', 'and', 'to', 'at', 'in', 'on', 'no', 'number', 'near', 'find', 'show', 'me', 'where', 'is', 'please'];
const KIND_WORD = new RegExp(`\\b(${KINDS.join('|')})\\b`);
const JOIN = 3;         // words that may have been one, or one that may have been so many
const GOOD = 0.35;      // the most of the words said that may be wrong
const NEAR_BEST = 0.15; // how much worse than the best is still worth showing

type Run = [text: string, sound: string];
/** `text` is all of it but the small words, in order. */
export interface Name { text: string; said: string[]; kinds: string[]; runs: Run[] }

const spelling = (text: string) => text.normalize('NFD').replace(/[\u0300-\u036f'’]/g, '').toLowerCase()
  .replace(/&/g, ' and ').replace(/(\d)([a-z])/g, '$1 $2').replace(/[^a-z0-9]+/g, ' ').trim();

/** Alike for words that sound alike: "whycarry" and "waikare", "muller" and "mueller". */
const sound = (word: string) => word.replace(/^kn/, 'n').replace(/wh/g, 'w').replace(/ph/g, 'f').replace(/ck|c|q/g, 'k').replace(/z/g, 's')
  .replace(/[aeiou]?[iy]|[aeo]e|ee/g, 'i').replace(/ue|oo|ou|ow/g, 'u').replace(/(.)\1+/g, '$1').replace(/e$/, 'i');

const run = (words: string[]): Run => { const text = words.join(''); return [text, sound(text)]; };

function name(text: string, said: string[], kinds: string[]): Name {
  const runs: Run[] = [];
  said.forEach((_, i) => { for (let n = 1; n <= JOIN && i + n <= said.length; n++) runs.push(run(said.slice(i, i + n))); });
  return { text, said, kinds, runs };
}

export function readName(text: string): Name {
  const words = spelling(text).split(' ').map((w) => SAME[w] ?? w), said: string[] = [], kinds: string[] = [];
  const plain = (w: string | undefined) => w && KINDS.indexOf(w) < 0 && SKIP.indexOf(w) < 0;
  words.forEach((w, i) => {
    // "Camp Stream Hut" is not a campsite, nor is the Route Burn a route.
    if (plain(w) || (w && SKIP.indexOf(w) < 0 && plain(words[i + 1]))) said.push(w);
    else if (KINDS.indexOf(w) >= 0) kinds.push(w);
  });
  return name(words.filter((w) => SKIP.indexOf(w) < 0).join(' '), said, kinds);
}

/** Letters to add, drop or change to make one of the other, or `most` + 1. */
function edits(a: string, b: string, most: number): number {
  if (Math.abs(a.length - b.length) > most) return most + 1;
  let row = Array.from({ length: b.length + 1 }, (_, i) => i);
  for (let i = 1; i <= a.length; i++) {
    const next = [i];
    let least = i;
    for (let j = 1; j <= b.length; j++) {
      next[j] = Math.min(row[j] + 1, next[j - 1] + 1, row[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
      if (next[j] < least) least = next[j];
    }
    if (least > most) return most + 1;
    row = next;
  }
  return row[b.length];
}

/** How many letters of `heard` a name leaves unexplained, a slip counting for less the likelier it is. */
function wrong([heard, heardSound]: Run, name: Name): number {
  const digits = heard < 'a', slips = digits || heard.length < 4 ? 0 : Math.min(3, Math.floor(heard.length / 3));
  let least = heard.length;
  for (const [text, alikeText] of name.runs) {
    if (text === heard) return 0;
    if (digits) continue;
    if (heard.length > 2 && text.slice(0, heard.length) === heard) least = Math.min(least, 0.3);
    if (!slips) continue;
    const far = edits(heard, text, slips), alike = edits(heardSound, alikeText, slips - 1);
    if (far <= slips) least = Math.min(least, far * 1.2);
    if (alike < slips) least = Math.min(least, 0.4 + alike * 1.2);
  }
  return least;
}

/** What was heard, as every run of words that ends at each word. */
interface Heard { text: string; count: number; letters: number; kinds: string[]; ends: Run[][] }

function hear(text: string, said: string[], kinds: string[]): Heard {
  const ends = said.map((_, i) => {
    const runs: Run[] = [];
    for (let n = 1; n <= JOIN && n <= i + 1; n++) runs.push(run(said.slice(i + 1 - n, i + 1)));
    return runs;
  });
  return { text, count: said.length, letters: said.join('').length, kinds, ends };
}

/** 0 for just what was said, up to 1 for nothing like it. */
function misfit(heard: Heard, name: Name): number {
  const best = [0];  // of the first so many words
  heard.ends.forEach((runs, i) => { best.push(Math.min(...runs.map((r, n) => best[i - n] + wrong(r, name)))); });
  const last = heard.kinds[heard.kinds.length - 1], kind = !last || last === name.kinds[name.kinds.length - 1] ? 0 : name.kinds.indexOf(last) >= 0 ? 1 : 2;
  const bad = (heard.letters ? best[heard.count] / heard.letters : 0) + (Math.max(0, name.said.length - heard.count) + kind) * 0.02;
  // "Copland Track" begins "Copland Track to Welcome Flat Hut", and that is nearer to it than Copland Shelter.
  const begins = (name.text + ' ').indexOf(heard.text + ' ') === 0;
  return begins ? Math.min(bad, name.text === heard.text ? 0 : 0.02) : bad;
}

/** The likeliest first, and the nearest first among those as likely. */
export function search<T>(words: string, among: T[], nameOf: (t: T) => Name, away: (t: T) => number): T[] {
  const { text, said, kinds } = readName(words);
  if (!said.length) return among.filter((t) => kinds.length && kinds.every((k) => nameOf(t).kinds.indexOf(k) >= 0)).sort((a, b) => away(a) - away(b));
  const found = match(hear(text, said, kinds), among, nameOf, away);
  if (found.length || said.length < 2) return found;
  // What follows the kind says where: "Mueller Hut, Mount Cook".
  const kind = KIND_WORD.exec(words.toLowerCase());
  if (kind) {
    const before = words.slice(0, kind.index + kind[0].length), { length } = readName(before).said;
    if (length && length < said.length) return search(before, among, nameOf, away);
  }
  // A word too many, as in "Lake Angelus hut": the half that names the fewest is the telling one.
  const halves = [said.slice(1), said.slice(0, -1)].map((half) => match(hear(half.join(' '), half, kinds), among, nameOf, away)).filter((f) => f.length);
  return halves.sort((a, b) => a.length - b.length)[0] ?? [];
}

function match<T>(heard: Heard, among: T[], nameOf: (t: T) => Name, away: (t: T) => number): T[] {
  const found: { t: T; bad: number; away: number }[] = [];
  let least = GOOD;
  for (const t of among) {
    const bad = misfit(heard, nameOf(t));
    if (bad > Math.min(GOOD, least + NEAR_BEST)) continue;
    least = Math.min(least, bad);
    found.push({ t, bad: Math.round(bad * 50), away: away(t) });
  }
  return found.filter((f) => f.bad <= (least + NEAR_BEST) * 50).sort((a, b) => a.bad - b.bad || a.away - b.away).map((f) => f.t);
}
