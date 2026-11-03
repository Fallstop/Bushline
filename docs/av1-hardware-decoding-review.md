# Review ledger: AV1 hardware decoding (W6)

Reviews of [av1-hardware-decoding.md](av1-hardware-decoding.md) and the benchmark method in `spikes/av1-hw/`. Each round is a fresh Opus 5.5 (high effort) reviewer that does not edit. Verdicts: **fixed** (changed, with commit), **rejected** (with the reason), **noted** (accepted, no change needed).

## Round 1 (2026-11-03)

Reviewer: delegated Opus 5.5 (high effort), read-only. Verdict: NOT CLEAN (2 major, 12 minor, 6 nits). The reviewer re-derived the latency table, energy arithmetic, tile facts, correctness hashes and all AOSP and MapLibre citations, and found them correct. The findings:

| # | Severity | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | major | The two idle windows differ by up to 120 mW, so dav1d energy is 1.3–9.6 mJ, not "5.2–5.6". | fixed: `energy.py` reports before, after and mean baselines (`--reanalyse`); the doc gives the ranges, and stage 1 asks for a longer settle time |
| 2 | major | "Decode energy is small against the display" had no tile rate behind it. | fixed: uses W4's ~2.5 tiles/s, giving 30–85 mW of decode while panning; the battery claim is softened to "modest, unquantified" |
| 3 | minor | Committed `totalCpuMsPerTile` was divided by timed tiles only; `e1-platform` had a wrong mW figure and a wrong process name. | fixed: corrected formula, all runs recomputed; `e1-platform` codec CPU marked as not collected |
| 4 | minor | dav1d has no first-frame penalty; the "5–6 ms warm" figure was hardware only. | fixed |
| 5 | minor | Multi-thread throughput scales faster than linearly, so single-thread latency depends on CPU frequency. | fixed: caveat added; the map flight is the deciding number |
| 6 | minor | The per-tile emulation differs from CrabbyAvif (`importance`, low latency, libyuv) and is n=1. | fixed: differences listed; the platform row is named the only direct measurement |
| 7 | minor | Correctness was not re-checked after the plane-copy change. | fixed: `yuv_core.h` split out; `tools/yuv_test.cpp` (ASan, 864 cases, I420/NV12/NV21, padded strides) shows identical output; a device dump stays owed in stage 1 |
| 8 | minor | The share arithmetic did not follow from the stated assumptions. | fixed: recomputed as 19–23% of new phones with each assumption stated; the installed-base figure is a judgement |
| 9 | minor | The gate tests only the Pixel; MapBench had one session; the priority 1 recommendation was unmeasured. | fixed: an Android 16 mid-range dav1d run is added before stage 2; MapBench takes `--es sessions N`; priority 1 and `importance` go into stage 1 |
| 10 | minor | Decoding in the interceptor ignores cancelled requests. | fixed: design adds `isCanceled()` checks and newest-first; MapBench skips cancelled calls |
| 11 | minor | The memory estimate assumed four tiles in flight; the spike used `largeHeap`. | fixed: 10–40 MB depending on in-flight requests; `largeHeap` removed (`BmpRoute` keeps 32 BMPs); PSS and GC go into the map flight |
| 12 | minor | Route D was dismissed for the wrong reason. | fixed: listed as an unmeasured software-tier alternative |
| 13 | minor | MapBench counted no tiles on the platform route, and `frames` was racy. | fixed: tiles served are counted on every route; synchronised list; `@Volatile` flag |
| 14 | minor | Results did not record run settings; the operating-rate claim was broader than the runs. | fixed: settings and `warmupTiles` are recorded from now on; `runSettings` reconstructs the old ones from the command log; the claim lists exactly what ran. The hardware run did include rate 240 (`hw-prio0`). |
| 15 | nit | The run-to-run spread miscounted runs. | fixed |
| 16 | nit | The MPC session requirement is [5.1/H-1-2], in any codec combination. | fixed |
| 17 | nit | Qualcomm brief revisions differed from the copies served. | fixed: served revisions noted; 7 Gen 4 number added |
| 18 | nit | The slow-conversion figure (47 against ~40 ms) was inconsistent and not committed. | fixed: ~50 ms, with the pre-fix run committed as `prefix-session-hw-rgba` |
| 19 | nit | "Mid-run PSS" wording was wrong. | fixed |
| 20 | nit | Frames released while waiting for an input buffer were not counted as stale. | fixed in `Codec.kt` |

## Round 2 (2026-11-03)

Reviewer: a fresh delegated Opus 5.5 (high effort), read-only. Verdict: NOT CLEAN (1 major, 12 minor, 9 nits). The reviewer re-verified the tables, ratios, the share estimate, tile facts, correctness hashes and the `yuv_test` run. Round-1 findings #2, #4–#14 and #16–#20 were confirmed fixed; #1, #3 and #15 were reopened below.

| # | Severity | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | major | `--reanalyse` dropped the raw codec-process counters, so committed data no longer backed the CPU-per-tile figures. This reopens round-1 #3. | fixed: counters restored from `9eb74c1`; `analyse()` now persists `codecCpuMs`; all runs recomputed and committed |
| 2 | minor | `setupNs` did not cover `createByCodecName`, a property initialiser that runs before `init`, so "stop and release make up most of the remainder" was unsupported. | fixed: the timer now starts before creation; the doc relabels the figure configure+start, with creation, stop and release in the remainder |
| 3 | minor | The first hardware energy run could be analysed after all. | fixed: `reanalyse` works without stored counters; hardware is now 5.8–8.1 mJ over 2 runs |
| 4 | minor | The idle windows differed by up to 146 mW, not 120. | fixed: "about 150 mW" |
| 5 | minor | `importance` and `KEY_PRIORITY` do not make a video app take precedence. | fixed: importance ranks only Bushline's own codecs; the cross-app mitigations are release on `UI_HIDDEN` and reclaim handling |
| 6 | minor | "No profile above Main 10" contradicted the SDK note; Codec2 dav1d accepts profile 1. | fixed: cites `C2SoftDav1dDec.cpp` (`475269e`): accepts `PROFILE_AV1_1`, outputs YV12; no YUV444Flexible |
| 7 | minor | The bilinear recommendation ignored the nearest-chroma publishing gate. | fixed: chroma mode is decided per layer, the gate and test are updated with any switch, and a device bilinear dump comes first |
| 8 | minor | The spike rejected almost nothing and had no fallback. | fixed: `Avif.kt` checks profile, depth, subsampling, monochrome alpha, alpha size and transform properties; sessions follow tile size; MapBench falls back to AVIF on failure; production validations are listed for stage 2 |
| 9 | minor | MapBench recorded timeouts as fastest, filtered stalls by gap, counted tiles outside the window, and had no per-flight energy total. | fixed: timeouts recorded as null and counted; gaps within each step's window only; tiles and decodes counted in the window; `socNetMj` totals per baseline |
| 10 | minor | The go criterion had no threshold. | fixed: proposed thresholds (time-to-idle −30%, frames over 16.7 ms no worse, PSS within 30 MB, no timeouts or fallbacks, 3 runs each) |
| 11 | minor | "Fixes this on every phone" overclaimed. | fixed: scoped to the Pixel 9 Pro on Android 17, with the mid-range and Android 16 run in stage 1 |
| 12 | minor | Lifecycle gaps: fixed timeout, binder starvation, media server death, OkHttp dispatcher slots. | fixed: per-device-class timeouts with backoff and fallback counting; session cap with binder risk; both exception types; dispatcher sizing and a live-network flight. MapLibre's 20-per-host default was verified in `HttpRequestImpl` |
| 13 | nit | The probe covered too few configurations. | fixed: one tile per encoder configuration |
| 14 | nit | 3.6 should be 3.5. | fixed |
| 15 | nit | Multimedia rail "≤ 13 mJ" was exceeded (14.4). | fixed: "within ±15 mJ" |
| 16 | nit | The spread used two uncommitted runs; the four-session figure also had four dav1d alpha sessions. | fixed: both stated |
| 17 | nit | Counterpoint shares sum to 101%. | fixed: rounding noted |
| 18 | nit | The stage means included warm-up (25–50%), not "a small share". | fixed: stated in the doc; `Bench` now clears stages after warm-up |
| 19 | nit | Omitted costs: parse, the interceptor copy, MapLibre's JNI copies. | fixed: listed |
| 20 | nit | Sequential alpha then colour makes the alpha-heavy figure an upper bound. | fixed: stated |
| 21 | nit | Some comments restated code. | fixed: removed |
| 22 | nit | PSS sampling time, and CPU leaving out kernel work. | fixed: `energy.py` samples after the run ends; the caveat is in the doc |

## Round 3 (2026-11-04)

Reviewer: a fresh delegated Opus 5.5 (high effort), read-only. Verdict: NOT CLEAN (2 major, 9 minor, 4 nits). The tables, the energy, CPU and share arithmetic, the tile facts, correctness and all citations were re-verified. The findings were in the gate tool, the plan, and two round-2 fixes that were only partly complete.

| # | Severity | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | major | Time-to-idle included the fixed 1.5 s animation, which diluted the −30% threshold. | fixed: MapBench records `afterAnimationMs` (from the animation's end to idle) next to `toIdleMs`; the gate uses `afterAnimationMs` |
| 2 | major | The frame-gap metric counted waiting for tiles as slow frames. | fixed: jank only while the camera moves, plus MapLibre's encode and render times; post-animation gaps reported separately; the gate also requires SurfaceFlinger data |
| 3 | minor | `--es sessions 2` ran four dav1d instances, not the recommended shared configuration. | fixed: `shareAlpha` option in `CodecRoute`, Bench and MapBench; stage 1 tests both configurations; the table and cap (2–4 instances, counting alpha) match what is tested |
| 4 | minor | The lifecycle rules contradicted each other (fixed 500 ms and process-wide disable); this completes round-2 #12. | fixed: one rule, per-session recreate and backoff with per-device-class timeouts |
| 5 | minor | The memory estimate missed the Okio buffer and MapLibre's `bytes()` copies. | fixed: the 7-step chain (~7 MiB against ~2 MiB per tile), 20–50 MB transient; the gate's PSS limit is 50 MB; the raw-pixel patch saving restated |
| 6 | minor | `energy.py` with map flights: PSS timing, codec CPU window and tile counting were wrong; this completes round-2 #9 and #22. | fixed: MapBench and Bench write the marker around the timed window; `energy.py` reads codec CPU at its edges (`codecCpuWindow: timed`, no warm-up correction), samples PSS late in the idle-after window and leaves that tail out of the baseline; tiles are counted after the cancel check |
| 7 | minor | Volatile sources also skip the database read, so live-browsed tiles stop rendering offline. | fixed: effect stated, product decision requested |
| 8 | minor | No route for hardware decoders that hold frames. | fixed: the probe records whether frames come out without more input; forced `KEY_LOW_LATENCY`, then EOS plus flush, before rejecting |
| 9 | minor | The Android 16 mid-range run had no decision rule. | fixed: same go criteria; an allowlist row keeps failing device classes on the platform |
| 10 | minor | Colour metadata was not validated. | fixed in the spike (`nclx` required, matrix 1 or 6, alpha transforms checked) and in the stage-2 list |
| 11 | minor | "About 600 lines" for stage 2 was unsupported. | fixed: labelled a guess, 1,500–2,500 lines with tests |
| 12 | nit | Production already runs at OkHttp's 5 per host. | fixed |
| 13 | nit | Hardware/dav1d bit identity could not be reproduced from committed files. | fixed: `compare.py` reports pairwise byte equality; the committed correctness file shows 76/76 |
| 14 | nit | Imprecise statements: 12–21 ms, "more CPU", 12-step, the `pss()` docstring. | fixed |
| 15 | nit | `energy.py` used a constant idle time and a fixed results folder; stage 1 named no layers and had no zero-fetch rule. | fixed: windows come from the run's settings (`AV1_IDLE_MS` for new runs); results folder argument; aerial and Topo50; `fetchedFromServer` 0 required |

## Round 4 (2026-11-04), final round

Reviewer: a fresh delegated Opus 5.5 (high effort), read-only. Verdict: NOT CLEAN (0 blocker, 0 major, 5 minor, 7 nits). All the minor findings were in the stage-1 gate tooling and plan. The reviewer reproduced every committed latency, energy and correctness figure, including running a patched `--reanalyse` in `/tmp`. It also confirmed the MapLibre idle and fade behaviour that the gate relies on.

| # | Severity | Finding | Verdict |
| --- | --- | --- | --- |
| 1 | minor | MapLibre's frame-listener times are in seconds, and MapBench treated them as milliseconds. | fixed: converted from seconds; fields renamed `encode` and `render` |
| 2 | minor | "Tiles served" counted responses to cancelled calls, on the platform route too (OkHttp drops those). Round-3 #6 was only partly fixed. | fixed: every route counts only calls still live at hand-off; the doc states the remaining edge (cancelled after hand-off) |
| 3 | minor | The recommended "2 colour + 1 alpha" could not be run by MapBench. | fixed: the table lists the two runnable configurations (2 shared, or 2 + 2) |
| 4 | minor | The memory gate read PSS only at the end, not the transient peak, and nothing about GC. | fixed: PSS and heap sampled every 0.5 s (maximum reported), ART GC count and time deltas, and the gate uses `pssMaxKb` and `gc` |
| 5 | minor | `energy.py` would give silent zeros on phones without ODPM, and assumed Google's Codec2 HAL. | fixed: it stops when there are no rails; Codec2 HAL processes are found by `*media.c2*`; the doc says energy may be Pixel-only |
| 6 | nit | The refresh rate was not recorded. | fixed: `refreshHz`, and the gate requires 120 or like-for-like |
| 7 | nit | SurfaceFlinger polling inside energy windows biases energy. | fixed: SurfaceFlinger data comes from separate flights |
| 8 | nit | "Most of the time" overstated the codec lifecycle share; "about 2.5 tiles/s" is a ceiling. | fixed: "about half"; "up to 2.5 tiles/s" |
| 9 | nit | Run-count wording. | fixed: "both energy runs" |
| 10 | nit | MapBench wrote placeholder zeros that looked like measurements. | fixed: placeholders removed; the real stale-frame count reported |
| 11 | nit | Tooling polish: `mapsummary` lacked `afterAnimation`; the `yuv_test` build line had no ASan; `energy.py` ignored `AV1_RESULTS`. | fixed |
| 12 | nit | "Small MapLibre patch" understated a source build and fork. | fixed: the build and fork cost is in the design bullet |

The loop stops here, as agreed: four rounds. Round 4 had no blocker or major finding, and all twelve findings were fixed after it. These fixes were not reviewed again. Every finding across the four rounds was accepted; none was rejected.
