# Elevation core review

Scope: new shared `elevation` common code, common/JVM tests, attributed golden extracts and reference fixture tooling, plus `docs/elevation-core.md`. Existing route/tracking contracts and Android UI are unchanged. Native imagery is being implemented separately and is outside this review.

Author evidence: all 46 shared JVM tests pass. Full local fixture parity covers 251,001 posts plus 5,000 seeded queries and confirms 99,828 valid posts. Default tests use 29,830 bytes of attributed real-data extracts, without network or ignored terrain-object dependencies. Parent read the implementation and handoff, verified the JVM XML totals and checked whitespace.

The core deliberately takes NZGD2000 coordinates and returns NZVD2016 heights. Native loading, a WGS84 coordinate policy, profile/follow chainage alignment and UI integration are not claimed. Profiles retain missing intervals and distinguish observed partial climb from complete sampled climb. Performance measurements are a warmed desktop JVM run, not Android or battery evidence.

## Round 1 — GPT-6.1 Sol, High

**P2 — A snapped midpoint can conceal unsupported posts elsewhere in its cell span. Accepted and fixed.** A route moving slightly away from a grid line can have valid endpoints and a midpoint snapped onto the line, yet cross unsupported positive-weight corners later. The previous traversal declared that interval supported and reported complete climb. This is reachable within the declared numerical contract and admits a local correction.

Parent changed traversal to retain unsnapped endpoint geometry and check every post in each cell span's coordinate envelope, with the point sampler's monotone snapping applied to the envelope bounds. Point sampling itself is unchanged. The support check is conservative, includes posts becoming relevant across snap transitions, and preserves grid-line support and the work cap. No UI, datum, route or tracking contracts changed.

The new regression failed on the previous implementation. It now covers both axes and both directions; another test preserves constant-axis near-grid-line support. All 48 shared JVM tests pass with zero failures/errors/skips, including existing partial-climb, exact-grid-line and work-cap tests. Parent verified XML totals; whitespace checks pass. No findings declined or deferred.

## Round 2 — GPT-6.1 Sol, High

LGTM. Independent bounded numerical checks covered 5,000 segments in both directions without omitted contributing posts. The reviewer confirmed preserved snapping, grid bounds, gap handling and work caps. Existing JVM XML confirms all 48 tests pass; no files changed or builds rerun.

Closed after two rounds: one finding accepted and fixed, none declined or deferred. Native loader, coordinate policy, follow-chainage and UI integration remain separate work.
