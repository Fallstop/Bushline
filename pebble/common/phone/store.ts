import { fromBase64, toBase64 } from './bytes.ts';

const HOUR_MS = 3600000;
const INDEX = 'bytes';

/** An entry's size in characters and the hour it was last wanted. */
type Entry = [size: number, hour: number];

/** False when the phone has no room for it. */
function write(key: string, text: string): boolean {
  try {
    if (localStorage.getItem(key) !== text) localStorage.setItem(key, text);
    return true;
  } catch {
    return false;
  }
}

/**
 * localStorage, which each app has to itself. Documents stay until removed. Bytes are a cache: the
 * least recently used go when `budget` characters are spent.
 *
 * Phones hold the whole of localStorage in memory and may rewrite all of it for each change, so
 * nothing is written that is already there.
 */
export class Store {
  private readonly budget: number;
  private readonly now: () => number;
  private readonly entries: { [key: string]: Entry };

  constructor(budget: number, now: () => number = Date.now) {
    this.budget = budget;
    this.now = now;
    this.entries = this.get<{ [key: string]: Entry }>(INDEX) ?? {};
  }

  get<T>(key: string): T | null {
    try {
      return JSON.parse(localStorage.getItem('doc/' + key) ?? 'null') as T | null;
    } catch {
      // A write cut short must not stop every start after it.
      return null;
    }
  }

  /** False when the phone has no room, and what was there before then stays. */
  set(key: string, value: unknown): boolean {
    return write('doc/' + key, JSON.stringify(value));
  }

  remove(key: string): void { localStorage.removeItem('doc/' + key); }

  bytes(key: string): Uint8Array | null {
    const entry = this.entries[key], text = localStorage.getItem('bytes/' + key);
    if (!entry || text === null || text.length !== entry[0]) return null;
    if (entry[1] !== this.hour()) {
      entry[1] = this.hour();
      this.save();
    }
    return fromBase64(text);
  }

  /** False when there is no room, whether in the budget or on the phone. */
  put(key: string, bytes: Uint8Array): boolean {
    const text = toBase64(bytes), { entries } = this;
    if (text.length > this.budget) return false;
    let spent = text.length;
    for (const other of Object.keys(entries)) if (other !== key) spent += entries[other][0];
    const oldest = Object.keys(entries).filter((other) => other !== key).sort((a, b) => entries[a][1] - entries[b][1]);
    for (const other of oldest) {
      if (spent <= this.budget) break;
      spent -= entries[other][0];
      localStorage.removeItem('bytes/' + other);
      delete entries[other];
    }
    // Last in the index is newest, which settles ties within an hour. The index goes first: a stop
    // between the two then leaves a missing entry, and not bytes nothing knows of.
    delete entries[key];
    entries[key] = [text.length, this.hour()];
    this.save();
    if (write('bytes/' + key, text)) return true;
    delete entries[key];
    return false;
  }

  private hour(): number { return Math.floor(this.now() / HOUR_MS); }
  private save(): void { this.set(INDEX, this.entries); }
}
