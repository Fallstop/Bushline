import { crc32, utf8 } from './bytes.ts';
import { HttpError, jsonSince } from './http.ts';
import { plain } from './plain.ts';
import type { Store } from './store.ts';

/** A notice DOC has up for a place. `since` is the day it first went up, "16 Dec 2026", or ''. */
export interface Alert { heading: string; since: string; text: string }

const INTERVAL_MS = 15 * 60 * 1000;

/** The watch would break a line before the hyphen of "5-19 January". */
const joined = (text: string): string => plain(text).replace(/(\d)-(?=\d)/g, '$1\u2060-');

/** Many places share a notice, so each is kept once and `places` counts into `notices`. */
interface Kept {
  notices: [heading: string, since: string, text: string][];
  places: { [placeId: string]: number[] };
}
interface Check { asked: number; etag: string | null; checkedAt: number | null }

/** The id places.json and routes give a place: the CRC of the guide's feature id. */
export const placeId = (featureId: string): number => crc32(utf8(featureId));

/**
 * DOC's current alerts, by the rules of docs/tile-api.md "Live data": asked for at most every 15
 * minutes, kept for when there is no signal, and never cleared because a request failed.
 */
export class Alerts {
  private readonly url: string;
  private readonly store: Store;
  private readonly now: () => number;
  private kept: Kept;
  private check: Check;
  private asking: Promise<boolean> | null = null;

  constructor(url: string, store: Store, now: () => number = Date.now) {
    this.url = url;
    this.store = store;
    this.now = now;
    const kept = store.get<Kept>('alerts');
    this.kept = kept ?? { notices: [], places: {} };
    // An ETag without its alerts would only ever be told that nothing has changed.
    this.check = (kept && store.get<Check>('alerts-check')) ?? { asked: 0, etag: null, checkedAt: null };
  }

  /** When DOC was last checked, or null if these alerts have never been fetched. */
  get checkedAt(): number | null { return this.check.checkedAt; }

  at(place: number): Alert[] {
    return (this.kept.places[place] || []).map((i) => {
      const [heading, since, text] = this.kept.notices[i];
      return { heading, since, text };
    });
  }

  /** Asks if it is time to. True when a newer list came. */
  refresh(): Promise<boolean> {
    if (!this.asking) {
      const done = () => { this.asking = null; };
      this.asking = this.ask();
      this.asking.then(done, done);
    }
    return this.asking;
  }

  private async ask(): Promise<boolean> {
    if (Math.abs(this.now() - this.check.asked) < INTERVAL_MS) return false;
    let answer = null;
    try {
      answer = await jsonSince<unknown>(this.url, this.check.etag);
    } catch (error) {
      // With no answer at all, the next chance of signal is worth taking at once.
      if (error instanceof HttpError && !error.status) return false;
    }
    const read = answer && condense(answer.body);
    if (read) {
      this.kept = read.kept;
      this.check = { asked: this.now(), etag: answer!.etag, checkedAt: read.checkedAt };
      if (!this.store.set('alerts', this.kept)) return true;
    } else this.check = { ...this.check, asked: this.now() };
    this.store.set('alerts-check', this.check);
    return !!read;
  }
}

interface Body { schemaVersion: unknown; dataset: unknown; checkedAt: unknown; features: unknown }
interface Feature { id?: unknown; properties?: { alerts?: unknown } | null }
interface DocAlert { heading?: unknown; date?: unknown; blocks?: unknown; links?: unknown }

/** Null when the document is not one this script knows. A bad record in it is left out. */
function condense(document: unknown): { kept: Kept; checkedAt: number } | null {
  const body = document as Body | null;
  if (!body || body.schemaVersion !== 1 || body.dataset !== 'doc-guide' || !Array.isArray(body.features)) return null;
  const checkedAt = typeof body.checkedAt === 'string' ? Date.parse(body.checkedAt) : NaN;
  if (isNaN(checkedAt)) return null;

  const kept: Kept = { notices: [], places: {} }, numbers = new Map<string, number>();
  for (const feature of body.features as (Feature | null)[]) {
    const id = feature?.id, alerts = feature?.properties?.alerts;
    if (typeof id !== 'string' || !Array.isArray(alerts)) continue;
    const here: number[] = [];
    for (const alert of alerts as (DocAlert | null)[]) {
      const { heading, date, blocks, links } = alert ?? {};
      if (typeof heading !== 'string' || !Array.isArray(blocks)) continue;
      const notice: Kept['notices'][number] = [joined(heading), ...words(blocks, typeof date === 'string' ? date : '', Array.isArray(links) ? links : [])];
      const key = JSON.stringify(notice);
      let number = numbers.get(key);
      if (number === undefined) {
        numbers.set(key, number = kept.notices.length);
        kept.notices.push(notice);
      }
      here.push(number);
    }
    if (here.length) kept.places[placeId(id)] = here;
  }
  return { kept, checkedAt };
}

const DAY = '(\\d{1,2} [A-Z][a-z]+ \\d{4})';
const FIRST = new RegExp(`First published on ${DAY}`);
const ONLY_DATES = new RegExp(`^First published on ${DAY}\\.( Last reviewed on ${DAY}\\.)?$`);

/** The day an alert went up and its text, a line for each block, less the dates DOC ends it with and the lines that only link to something. */
function words(blocks: unknown[], reviewed: string, links: ({ text?: unknown } | null)[]): [since: string, text: string] {
  let since = reviewed;
  const lines: string[] = [];
  for (const block of blocks) {
    if (!Array.isArray(block) || typeof block[0] !== 'string' || typeof block[1] !== 'string' || links.some((link) => link?.text === block[1])) continue;
    const text = joined(block[1]), first = FIRST.exec(text);
    if (first) since = first[1];
    if (text && !ONLY_DATES.test(text)) lines.push(block[0] === 'li' ? '- ' + text : text);
  }
  return [since.replace(/([A-Z][a-z]{2})[a-z]+/, '$1'), lines.join('\n')];
}
