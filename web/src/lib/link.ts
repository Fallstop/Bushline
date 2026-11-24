// How fast the link has been so far, from the downloads the page has already made.

/** Downloads smaller than this say more about latency than about the link's rate. */
const BIG = 20_000;
/** With less than this in such downloads there is too little to go by (they came from a cache). */
const MIN_BYTES = 150_000;
/** A link slower than this (bytes per second, about 12 Mbit/s) is slow: a megabyte download holds up another for most of a second. */
const SLOW_BYTES_PER_S = 1_500_000;

/**
 * Whether the page's larger downloads so far (its scripts, mostly) arrived slowly: their bytes
 * over the time any of their bodies was arriving. Waiting for a server to answer, and the gaps
 * between requests, do not count. False when they came from a cache, where there is nothing to go
 * by (and the rest is likely cached too). The browser's own estimate (navigator.connection) is
 * missing from Safari and Firefox and, in testing, far out on a fresh Chrome profile.
 */
export function linkIsSlow(): boolean {
  const big = (performance.getEntriesByType('resource') as PerformanceResourceTiming[])
    .filter((e) => e.transferSize >= BIG && e.responseEnd > e.responseStart && e.responseStart > 0)
    .sort((a, b) => a.responseStart - b.responseStart);
  const bytes = big.reduce((sum, e) => sum + e.transferSize, 0);
  if (bytes < MIN_BYTES) return false;
  // The union of the intervals in which a body was arriving.
  let ms = 0, until = 0;
  for (const e of big) {
    ms += Math.max(0, e.responseEnd - Math.max(e.responseStart, until));
    until = Math.max(until, e.responseEnd);
  }
  return bytes / (Math.max(ms, 1) / 1000) < SLOW_BYTES_PER_S;
}
