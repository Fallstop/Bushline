# Native foundation review

Section 1: compact Alidade prototype, native offline map, shared geometry and build/CI setup. The download and tracking cores and separate terrain spike have their own reviews.

## Round 1 — GPT-6.1 Sol, High

Three findings accepted after checking correctness, reachability, scope, proportionality and risk. All are local corrections within the foundation; no external contract or deployment changes are needed.

| Finding | Judgment and action | State |
| --- | --- | --- |
| P2: map ruler uses logical-pixel scale in a physical-pixel canvas | All three camera readouts divide by the MapView's pixel ratio. | Fixed by Opus; real MapLibre unprojection measures 499.44 m for a 500 m interval. Regression fails on the old code. |
| P2: the plate obscures Layers | Layers now sits above the plate, with bounded height, fixed Close/title, scrolling content and Back handling. The zoom column hides in windows too short to fit without overlapping the bezel. | Fixed by Opus; Full Sky and short-window interaction regressions fail on the old code and pass with the correction. |
| P3: profile downsampling can lose the endpoint | Floating-point truncation loses sample 241 when reducing 242 samples to 240. Explicitly retain the final sample; interior sampling stays unchanged. | Fixed; targeted JVM regression passes. |

No findings declined or deferred. Round 2 follows the native corrections.

Correction validation: 13 instrumentation tests, 34 shared JVM tests, 52 Android unit tests, lint and debug build passed. Two pre-existing download storage lint warnings remain. A loopback download test assumed socket reads ended on exactly 1 MiB; its assertion now checks the exact reported durable offset and bounds the checkpoint overshoot to less than one read buffer. Production transfer logic is unchanged.

The corrected `DownloadHttpTest` class passed independently after that assertion change.

## Round 2 — GPT-6.1 Sol, High

**LGTM.** Read-only recheck confirmed all three corrections and regression coverage, with no actionable defects. Stopped after two rounds: three fixes, no declines or deferrals.

The endpoint regression checks count, both endpoints and strictly increasing chainage. `:shared:jvmTest --tests nz.bushline.shared.FormatAndRulerTest` passed on 2026-11-01 with JDK 21, incremental compilation disabled and the in-process compiler.

The inline prototype artifact was also checked with `html_preview` (390 px, 860 px content height, no console messages) and displayed with `html_render`. This verifies the HTML concept, not native device appearance. Native visual validation remains blocked by the device screenshot bridge documented in `android-environment.md`.
