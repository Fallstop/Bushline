// How fast the link has been so far, from the downloads the page has already made.

/** Below this many bytes the downloads say too little (they came from a cache, or were tiny). */
const MIN_BYTES = 150_000;
/** A link slower than this (bytes per second, about 12 Mbit/s) is slow: a megabyte download holds up another for most of a second. */
const SLOW_BYTES_PER_S = 1_500_000;

/**
 * Whether the page's own code and styles arrived slowly: their bytes over the time they took,
 * first request to last response. False when they came from a cache, where there is nothing to
 * go by (and the rest is likely cached too). The browser's own estimate (navigator.connection)
 * is missing from Safari and Firefox and, in testing, far out on a fresh Chrome profile.
 */
export function linkIsSlow(): boolean {
  const entries = (performance.getEntriesByType('resource') as PerformanceResourceTiming[]).filter((e) => e.transferSize > 0 && e.responseEnd > 0);
  const bytes = entries.reduce((sum, e) => sum + e.transferSize, 0);
  if (bytes < MIN_BYTES) return false;
  const seconds = (Math.max(...entries.map((e) => e.responseEnd)) - Math.min(...entries.map((e) => e.requestStart || e.fetchStart))) / 1000;
  return seconds > 0 && bytes / seconds < SLOW_BYTES_PER_S;
}
