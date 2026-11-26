// How old DOC's alerts are, and what a page may say about them (docs/doc-guide.md "Refresh").
// A daily job refreshes them and republishes at least weekly, so past 3 days they may have
// changed, and past 14 the refresh has stopped. Self-contained, for `node --test`.

export type AlertFreshness = 'fresh' | 'aging' | 'stale';

export interface AlertAge {
  /** When DOC's alert list was fetched (or the guide's snapshot date when the data has no fetch time). */
  at: Date;
  days: number;
  freshness: AlertFreshness;
}

const DAY = 86400000;
export const MAY_BE_OUT_OF_DATE_DAYS = 3;
export const STOPPED_DAYS = 14;

/** `fetchedAt` is UTC ISO; the fallback `snapshotDate` is a bare date, read as its start (the older reading). */
export function alertAge(fetchedAt: string | undefined, snapshotDate: string | undefined, now: Date = new Date()): AlertAge | null {
  const at = fetchedAt ? new Date(fetchedAt) : snapshotDate ? new Date(`${snapshotDate}T00:00:00Z`) : null;
  if (!at || Number.isNaN(at.getTime())) return null;
  const days = Math.max(0, (now.getTime() - at.getTime()) / DAY);
  return { at, days, freshness: days > STOPPED_DAYS ? 'stale' : days > MAY_BE_OUT_OF_DATE_DAYS ? 'aging' : 'fresh' };
}

/** "26 Nov 2026" in the reader's own time zone. */
export const formatDay = (d: Date) => d.toLocaleDateString('en-NZ', { day: 'numeric', month: 'short', year: 'numeric' });
