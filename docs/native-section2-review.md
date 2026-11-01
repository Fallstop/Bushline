# Native section 2 review

Scope: Android integration of the reviewed download/storage and tracking cores, plus the compact Alidade UI. The full file list and author evidence are in [native-section2.md](native-section2.md). Foundation and core reviews remain recorded separately.

Author validation before review: 34 shared JVM tests, 33 shared Android-host tests, 82 app host tests and 24 emulator instrumentation tests passed. Debug build and lint passed, with only two existing `UsableSpace` warnings. The author visually checked permission flows, live position, GNSS, section following, notification controls, process recovery and landscape using the device tools.

Current scope limitations: no deployed production pack origin; only tested Anchorage render inputs are accepted; no guaranteed background downloads; no physical GNSS/compass, Doze, API 26 or battery validation; no route editor, verified profile elevations, heading-up map or production 3D terrain. Tests against a loopback pack server demonstrate client integration, not public service availability.

## Round 1 — GPT-6.1 Sol, High

Three P2 findings accepted after tracing the code. Each is reachable within section 2, contradicts its stated failure/freshness behavior, and admits a local correction without changing external contracts:

- **Notification remains matched after a gap or fix loss.** Opus added shared `FollowStatusRules` for the strip and notification, requiring a fresh, gap-free match and qualifying all other remaining distances as last matched. One cancellable refresh removes the trusted claim at the 30-second freshness boundary without polling or a wake lock. Resume clears the displayed match until a new fix. Host tests cover boundary age, gaps, rejections, unknown clocks and recovered sessions; a device regression proves both surfaces become stale with no further fix and before the durable 35-second loss gap.
- **Journal failure leaves the foreground service and recording demand alive.** Parent changed the service state collector to finish an attached recording when the store becomes STOPPED. A new instrumentation regression closes the real journal backing file, triggers a gap write and requires both notification and recording demand to disappear. Both `TrackingServiceTest` device tests pass on emulator-5554, including the existing pause/resume/end flow.
- **Failed pause overwrites STOPPED with PAUSED.** Parent moved the PAUSED transition inside the guarded successful pause/flush operation. A new host regression forces an actual journal IO failure and requires STOPPED, dismissal and starting a new recording to remain usable. All seven `SessionStoreTest` cases pass; test APK compilation also succeeds.

Reviewer inspected source and existing reports; no tests or device actions were rerun during review. No findings were declined or deferred.

After all three corrections: 89 app host tests pass, lint/build pass with the same two existing warnings, and all nine tests in the affected `TrackingServiceTest` and `LiveChromeTest` device classes pass. Parent verified the XML totals. Unaffected shared and pack/map/manifest device classes were not rerun; the earlier full-device run remains 24/24.

## Round 2 — GPT-6.1 Sol, High

**P2 — Fresh non-matched classifications did not schedule their age refresh. Accepted and fixed.** The shared status becomes “No recent fix” after 30 seconds for OFF_ROUTE, AMBIGUOUS and DISCONTINUITY, but the notification timer was restricted to trusted matches. A 24-second-old off-route fix could therefore leave its old notification label visible until the 35-second receipt-based loss timer, while the strip already showed stale status.

Parent widened only the scheduling rule to every active, fresh projection classification whose label changes with age. Paused/stopped, problem, gap, rejection, waiting, unknown-clock and already-stale states remain unscheduled. Presentation wording and layout are unchanged. A new host regression failed on the prior code at OFF_ROUTE; it now covers every projection status and the states that do not need timers. The device silence regression now covers an off-route fix following a matched fix, retaining the last-matched qualifier.

The three original findings otherwise checked clean. Final correction validation: all 91 app host tests, lint and debug build pass, with the same two existing lint warnings. All ten tests in `TrackingServiceTest` and `LiveChromeTest` pass on emulator-5554, including both matched and off-route silence regressions. The off-route test retains an earlier match, then supplies a 24-second-old off-route fix; both surfaces become stale before the durable loss timer, with no additional fixes.

## Round 3 — GPT-6.1 Sol, High

LGTM. The fresh reviewer found no actionable defects in the scheduling correction or regression coverage and confirmed the earlier fixes remain preserved. Review was read-only; no additional test or device runs were required.

Closed after three rounds: four findings accepted and fixed, none declined or deferred. Final correction evidence remains 91 passing app host tests, ten passing affected device tests, and passing lint/build with the two existing warnings. The broader device and product limitations above remain open.
