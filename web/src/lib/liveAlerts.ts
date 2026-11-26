// DOC's alerts served live, outside releases, at /v1/live/doc-alerts.json (the live-alerts
// contract). The release's alerts stay the baseline: a missing route, a failure or a bad body
// never clears what is shown, and whichever copy was checked more recently wins.
// Self-contained (type imports only), for `node --test`.

import type { Alerts, GuideAlert } from './guide';

export const LIVE_ALERTS_URL = '/v1/live/doc-alerts.json';
/** The least time between two requests that got an answer. */
// 14, not 15: the page's 15-minute timer would otherwise land just inside the gate and skip.
export const LIVE_MIN_INTERVAL_MS = 14 * 60 * 1000;

/** One copy of the alerts: when DOC was last checked for them, and each page's list. */
export interface AlertSet {
  /** ISO time; for the release, its `doc-alerts` source's acquiredAt (else the newest fetchedAt, else the snapshot date). */
  checkedAt?: string;
  byId: Map<string, Alerts>;
  /** The live body's credit line, when this copy is the live one. */
  attribution?: string;
}

/** A live body, or null when it is not one this client understands. */
export function parseLive(body: unknown): AlertSet | null {
  const b = body as { schemaVersion?: unknown; dataset?: unknown; checkedAt?: unknown; features?: unknown; attribution?: unknown };
  if (!b || typeof b !== 'object' || b.schemaVersion !== 1 || b.dataset !== 'doc-guide') return null;
  if (typeof b.checkedAt !== 'string' || Number.isNaN(Date.parse(b.checkedAt)) || !Array.isArray(b.features)) return null;
  const byId = new Map<string, Alerts>();
  for (const f of b.features as { id?: unknown; properties?: { alerts?: unknown } }[]) {
    const list = f?.properties?.alerts;
    if (typeof f?.id !== 'string' || !Array.isArray(list)) continue;
    const alerts = cleanAlerts(list);
    // Every alert in this copy is as fresh as the check that produced it.
    if (alerts.length) byId.set(f.id, { alerts, fetchedAt: b.checkedAt });
  }
  return { checkedAt: b.checkedAt, byId, attribution: typeof b.attribution === 'string' ? b.attribution : undefined };
}

const isBlock = (x: unknown): x is GuideAlert['blocks'][number] => Array.isArray(x) && x.length === 2 && typeof x[0] === 'string' && typeof x[1] === 'string';

/**
 * Only alerts the page can show: a string heading and blocks of [kind, text] strings (other
 * blocks dropped), an optional string date, and well-formed https links. Anything else is left
 * out, so one bad record cannot break a page.
 */
export function cleanAlerts(list: unknown): GuideAlert[] {
  if (!Array.isArray(list)) return [];
  const out: GuideAlert[] = [];
  for (const a of list as Partial<Record<keyof GuideAlert, unknown>>[]) {
    if (!a || typeof a.heading !== 'string' || !Array.isArray(a.blocks)) continue;
    const links = Array.isArray(a.links)
      ? (a.links as { text?: unknown; url?: unknown }[]).filter(
          (l): l is { text: string; url: string } => typeof l?.text === 'string' && typeof l?.url === 'string' && /^https:\/\/[^\s]+$/.test(l.url),
        )
      : [];
    out.push({
      heading: a.heading,
      blocks: a.blocks.filter(isBlock),
      ...(typeof a.date === 'string' ? { date: a.date } : {}),
      ...(links.length ? { links } : {}),
    });
  }
  return out;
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
