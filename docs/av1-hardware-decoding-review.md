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
