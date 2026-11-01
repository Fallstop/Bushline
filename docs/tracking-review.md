# Tracking core review

Scope: shared section progress/fix policy and Android recording and sensor adapters, before foreground-service and UI integration.

## Round 1 — GPT-6.1 Sol, High

Two P2 findings accepted after checking correctness, reachability, scope, proportionality and risk. Both affect supported inputs and can be corrected within the existing matching/policy modules without new dependencies or persisted-schema changes.

| Finding | Correction | Verification |
| --- | --- | --- |
| Ordinary dense route vertices can appear to be separate branches | Retain local minima along the route: discard a clamped endpoint when its adjoining segment projects closer elsewhere; deduplicate the same vertex. Preserve separate interior minima and true loop/crossing ambiguity. | Added sparse/dense equivalence, forward/reverse, corner/repeated-vertex, clipped endpoint and actual parallel-branch regressions. |
| A stale older callback writes a false gap and clears continuity | Classify same-boot older callbacks before age or quality rejection. Other-boot callbacks still fail explicitly. | Added retained branch-anchor test and a recorder replay asserting START, FIX, FIX, STOP with no gap after a delayed callback. |

Four new tests added. The native-fix owner's final validation passed all 34 shared JVM and 52 Android unit tests, including these regressions, with Gradle work serialized. No declines or deferrals.

## Round 2 — GPT-6.1 Sol, High

**LGTM.** The fresh review found no further actionable defects. The source review loop stopped after two rounds with both findings fixed and none declined or deferred. The new regressions also passed in the native-fix owner's final test run.
