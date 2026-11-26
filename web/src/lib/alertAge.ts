// How old DOC's alerts are, and when a page mentions it (docs/tile-api.md "Live data"). A copy a
// few days old only matters for alerts DOC posted recently: those are the ones that change. Past
// 14 days nothing has checked DOC for two weeks, so the date is always shown. Self-contained, for
// `node --test`.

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

/** An alert this much younger than the copy may well have changed since; older ones rarely do. */
export const NEW_ALERT_DAYS = 30;

const MONTHS = ['january', 'february', 'march', 'april', 'may', 'june', 'july', 'august', 'september', 'october', 'november', 'december'];

/** "3 February 2026" as that UTC day, or null. */
export function parseDocDate(s: string | undefined): Date | null {
  const m = s?.match(/^\s*(\d{1,2}) ([A-Za-z]+) (\d{4})\s*$/);
  const month = m ? MONTHS.indexOf(m[2].toLowerCase()) : -1;
  return m && month >= 0 ? new Date(Date.UTC(+m[3], month, +m[1])) : null;
}

/** When DOC first posted an alert (its text ends "First published on 3 February 2026. …"), else when it was last reviewed. */
export function alertSince(a: { date?: string; blocks: [string, string][] }): Date | null {
  for (const [, text] of a.blocks) {
    const m = text.match(/First published on (\d{1,2} [A-Za-z]+ \d{4})/);
    if (m) return parseDocDate(m[1]);
  }
  return parseDocDate(a.date);
}

/** Whether a page shows when its alerts were checked without being opened. */
export function showChecked(age: AlertAge | null, since: (Date | null)[]): boolean {
  if (!age || age.freshness === 'fresh') return false;
  if (age.freshness === 'stale') return true;
  return since.some((d) => !d || age.at.getTime() - d.getTime() < NEW_ALERT_DAYS * DAY);
}

/** "since 24 Nov" for the last two months, else "since Mar 2019". DOC's dates are New Zealand days, kept as UTC. */
export function formatSince(d: Date, now: Date = new Date()): string {
  const recent = now.getTime() - d.getTime() < 60 * DAY;
  return `since ${d.toLocaleDateString('en-NZ', recent ? { day: 'numeric', month: 'short', timeZone: 'UTC' } : { month: 'short', year: 'numeric', timeZone: 'UTC' })}`;
}
