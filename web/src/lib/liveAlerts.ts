// DOC's alerts served live, outside releases, at /v1/live/doc-alerts.json (the live-alerts
// contract). The release's alerts stay the baseline: a missing route, a failure or a bad body
// never clears what is shown, and whichever copy was checked more recently wins.
// Self-contained (type imports only), for `node --test`.

import type { Alerts, GuideAlert } from './guide';

export const LIVE_ALERTS_URL = '/v1/live/doc-alerts.json';
/** The least time between two requests that got an answer. */
export const LIVE_MIN_INTERVAL_MS = 15 * 60 * 1000;

/** One copy of the alerts: when DOC was last checked for them, and each page's list. */
export interface AlertSet {
  /** ISO time; for the release, its `doc-alerts` source's acquiredAt (else the newest fetchedAt, else the snapshot date). */
  checkedAt?: string;
  byId: Map<string, Alerts>;
}

/** A live body, or null when it is not one this client understands. */
export function parseLive(body: unknown): AlertSet | null {
  const b = body as { schemaVersion?: unknown; dataset?: unknown; checkedAt?: unknown; features?: unknown };
  if (!b || typeof b !== 'object' || b.schemaVersion !== 1 || b.dataset !== 'doc-guide') return null;
  if (typeof b.checkedAt !== 'string' || Number.isNaN(Date.parse(b.checkedAt)) || !Array.isArray(b.features)) return null;
  const byId = new Map<string, Alerts>();
  for (const f of b.features as { id?: unknown; properties?: { alerts?: unknown } }[]) {
    const list = f?.properties?.alerts;
    if (typeof f?.id !== 'string' || !Array.isArray(list)) continue;
    // Every alert in this copy is as fresh as the check that produced it.
    byId.set(f.id, { alerts: (list as GuideAlert[]).map(cleanLinks), fetchedAt: b.checkedAt });
  }
  return { checkedAt: b.checkedAt, byId };
}

/** Links are shown as they come, so only well-formed https ones are kept. */
function cleanLinks(a: GuideAlert): GuideAlert {
  if (!a.links) return a;
  const links = a.links.filter((l) => typeof l?.text === 'string' && typeof l?.url === 'string' && /^https:\/\/[^\s]+$/.test(l.url));
  return { ...a, links: links.length ? links : undefined };
}

const time = (iso?: string) => (iso ? Date.parse(iso) : NaN);

/** The live copy when there is one and it was checked no earlier than the release's; else the release's. */
export function choose(release: AlertSet, live: AlertSet | null): AlertSet {
  if (!live) return release;
  const r = time(release.checkedAt);
  return Number.isNaN(r) || time(live.checkedAt) >= r ? live : release;
}

type Fetch = (url: string, init: RequestInit) => Promise<Response>;

/**
 * Keeps the newest good live copy. `refresh` asks at most once per LIVE_MIN_INTERVAL_MS after an
 * answer (a network failure does not count, so coming back online asks again at once), sends the
 * last ETag, and reports whether the copy changed.
 */
export class LiveAlerts {
  copy: AlertSet | null = null;
  private etag: string | null = null;
  private answeredAt = -Infinity;
  private busy = false;

  private readonly fetchFn: Fetch;
  private readonly now: () => number;
  /** Keeps a good body for the next visit. */
  private readonly keep: (text: string, etag: string | null) => void;

  constructor(fetchFn: Fetch, now: () => number = Date.now, keep: (text: string, etag: string | null) => void = () => {}) {
    this.fetchFn = fetchFn;
    this.now = now;
    this.keep = keep;
  }

  async refresh(): Promise<boolean> {
    if (this.busy || this.now() - this.answeredAt < LIVE_MIN_INTERVAL_MS) return false;
    this.busy = true;
    try {
      const headers: Record<string, string> = {};
      if (this.etag) headers['If-None-Match'] = this.etag;
      const res = await this.fetchFn(LIVE_ALERTS_URL, { headers, cache: 'no-store' });
      this.answeredAt = this.now();
      if (res.status !== 200) return false; // 304 unchanged; 404 no live route yet; anything else, keep what we have
      const text = await res.text();
      const copy = parseLive(JSON.parse(text));
      if (!copy) return false;
      this.copy = copy;
      this.etag = res.headers.get('ETag');
      this.keep(text, this.etag);
      return true;
    } catch {
      return false;
    } finally {
      this.busy = false;
    }
  }

  /** A copy kept from an earlier visit, used until the network answers. */
  restore(body: unknown, etag: string | null) {
    const copy = parseLive(body);
    if (!copy || (this.copy && time(this.copy.checkedAt) >= time(copy.checkedAt))) return;
    this.copy = copy;
    this.etag = etag;
  }
}
