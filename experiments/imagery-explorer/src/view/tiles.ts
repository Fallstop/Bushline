/**
 * Bounded tile fetcher: a priority queue with a concurrency cap, aborts for
 * tiles no longer wanted, and an LRU of encoded blobs bounded by bytes/count.
 */

export type TileFormat = 'avif' | 'webp' | 'png' | 'unknown';

export interface TileEntry {
  url: string;
  state: 'queued' | 'loading' | 'ready' | 'error';
  objectUrl: string | null;
  blob: Blob | null;
  bytes: number;
  format: TileFormat;
  error: string | null;
  priority: number;
  lastUsed: number;
  ctrl: AbortController | null;
}

export interface StoreStats { requested: number; aborted: number; ready: number; errors: number; cachedBytes: number; inflight: number }

/** Sniff the container so a substituted format can never pass as AVIF/WebP. */
export function sniff(head: Uint8Array): TileFormat {
  const ascii = (a: number, b: number) => String.fromCharCode(...head.subarray(a, b));
  if (head.length >= 12 && ascii(4, 8) === 'ftyp' && /^(avif|avis)$/.test(ascii(8, 12))) return 'avif';
  if (head.length >= 12 && ascii(0, 4) === 'RIFF' && ascii(8, 12) === 'WEBP') return 'webp';
  if (head.length >= 8 && head[0] === 0x89 && ascii(1, 4) === 'PNG') return 'png';
  return 'unknown';
}

export class TileStore {
  private entries = new Map<string, TileEntry>();
  private wanted = new Map<string, Map<string, number>>();
  private active = 0;
  private clock = 0;
  readonly stats: StoreStats = { requested: 0, aborted: 0, ready: 0, errors: 0, cachedBytes: 0, inflight: 0 };

  constructor(
    private onChange: () => void,
    private maxBytes = 96 * 1024 * 1024,
    private maxEntries = 600,
    private concurrency = 6,
  ) {}

  get(url: string): TileEntry | undefined {
    const e = this.entries.get(url);
    if (e) e.lastUsed = ++this.clock;
    return e;
  }

  failDecode(url: string, objectUrl: string): void {
    const e = this.entries.get(url);
    // A late image event must not invalidate a replacement cache entry.
    if (!e || e.state !== 'ready' || e.objectUrl !== objectUrl) return;
    URL.revokeObjectURL(objectUrl);
    this.stats.cachedBytes -= e.bytes;
    this.stats.ready--;
    this.stats.errors++;
    e.objectUrl = null;
    e.blob = null;
    e.bytes = 0;
    e.state = 'error';
    e.error = `Browser could not decode ${e.format.toUpperCase()} image`;
    this.onChange();
  }

  /** Replace one owner's wanted set (url → priority, lower first). */
  want(owner: string, urls: Map<string, number>): void {
    this.wanted.set(owner, urls);
    const union = this.union();
    for (const [url, prio] of union) {
      let e = this.entries.get(url);
      if (!e) {
        e = { url, state: 'queued', objectUrl: null, blob: null, bytes: 0, format: 'unknown', error: null, priority: prio, lastUsed: ++this.clock, ctrl: null };
        this.entries.set(url, e);
      }
      e.priority = prio;
      e.lastUsed = ++this.clock;
    }
    for (const e of [...this.entries.values()]) {
      if (union.has(e.url)) continue;
      if (e.state === 'queued') this.entries.delete(e.url);
      else if (e.state === 'loading') {
        e.ctrl?.abort();
        this.stats.aborted++;
      }
    }
    this.pump();
  }

  private union(): Map<string, number> {
    const out = new Map<string, number>();
    for (const m of this.wanted.values()) for (const [u, p] of m) out.set(u, Math.min(p, out.get(u) ?? Infinity));
    return out;
  }

  private pump(): void {
    while (this.active < this.concurrency) {
      let next: TileEntry | null = null;
      for (const e of this.entries.values()) if (e.state === 'queued' && (!next || e.priority < next.priority)) next = e;
      if (!next) break;
      void this.load(next);
    }
  }

  private async load(e: TileEntry): Promise<void> {
    e.state = 'loading';
    e.ctrl = new AbortController();
    this.active++;
    this.stats.requested++;
    this.stats.inflight = this.active;
    try {
      const res = await fetch(e.url, { signal: e.ctrl.signal });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const blob = await res.blob();
      const format = sniff(new Uint8Array(await blob.slice(0, 16).arrayBuffer()));
      e.blob = blob;
      e.bytes = blob.size;
      e.format = format;
      e.objectUrl = URL.createObjectURL(blob);
      e.state = 'ready';
      this.stats.ready++;
      this.stats.cachedBytes += blob.size;
    } catch (err) {
      if (e.ctrl?.signal.aborted) {
        this.entries.delete(e.url);
      } else {
        e.state = 'error';
        e.error = err instanceof Error ? err.message : String(err);
        this.stats.errors++;
      }
    } finally {
      e.ctrl = null;
      this.active--;
      this.stats.inflight = this.active;
      this.evict();
      this.pump();
      this.onChange();
    }
  }

  private evict(): void {
    const union = this.union();
    const ready = [...this.entries.values()].filter((e) => e.state !== 'loading' && e.state !== 'queued');
    ready.sort((a, b) => a.lastUsed - b.lastUsed);
    for (const e of ready) {
      if (this.stats.cachedBytes <= this.maxBytes && this.entries.size <= this.maxEntries) break;
      if (union.has(e.url)) continue;
      this.drop(e);
    }
  }

  private drop(e: TileEntry): void {
    if (e.objectUrl) URL.revokeObjectURL(e.objectUrl);
    if (e.state === 'ready') this.stats.cachedBytes -= e.bytes;
    this.entries.delete(e.url);
  }

  /** Ready blobs nearest the front of an owner's wanted list, for decode timing. */
  readyBlobs(owner: string, limit: number): TileEntry[] {
    const m = this.wanted.get(owner);
    if (!m) return [];
    return [...m.entries()].sort((a, b) => a[1] - b[1])
      .map(([u]) => this.entries.get(u))
      .filter((e): e is TileEntry => !!e && e.state === 'ready' && !!e.blob)
      .slice(0, limit);
  }

}
