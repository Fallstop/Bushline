# Release-backed map: review ledger

Sloop loop for W2 ([release-map.md](release-map.md)). Reviewers run as Claude Opus 5.5 at high effort, by the user's decision of 2026-11-03, replacing GPT-6.1 Sol for this section. Reviewers do not edit. Each round reviews the branch diff against `main`.

## Round 1 (head `add3638`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | The DOC effect in `MapHost` suspends for file IO, then touches the `Style` it captured. If a new style was set meanwhile, the old one throws | Valid | Return unless `isFullyLoaded` after the IO |
| 2 | Medium | `TileRuntime.refreshed()` falls back to an unguarded `lastVerified()`, so an unreadable snapshot crashes every offline start | Valid | One guarded `installed()` read used by both paths |
| 3 | Medium | Search measures every matching national track on the main thread, on each recomposition | Valid | `produceState` on `Dispatchers.Default`; nearest-vertex bearings only for the tracks kept |
| 4 | Low | Concurrent `DocMapFiles.prepare` calls share tmp files, and a half-written copy is trusted because existence is the only check | Valid | `prepare` is synchronized and writes a `complete` marker last; an unmarked directory is rewritten |
| 5 | Low | Pin naming took only the single nearest item, so a track 200 m away hid a hut 350 m away | Valid | Prefer a hut or campsite within 400 m, then a track within 150 m |
| 6 | Low | Sources & licences said "none in view" for layers the basemap or zoom does not draw | Valid | `LayerCredit.drawn` tells the cases apart; undrawn layers just give their count |
| 7 | Low | The ledger linked from release-map.md did not exist | Valid | This file |

Tests added: `DocQueriesTest` (pin naming, nearest ordering, marker rewrite) and the `drawn` cases in `MapCreditsTest`.

## Round 2 (head `e2b8458`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Low | Opening a saved route built the whole national route graph (0.9–1.5 s, then held for the process) just to name the tracks each leg follows, contradicting release-map.md | Valid | `PlanMath.along` names tracks by ID from the snapshot; only planning builds the graph |
| 2 | Low | While a national search ran, the page said "Nothing called “q”", and later keystrokes could show the previous query's results | Valid | Results carry their query; the empty text shows only for a finished search of the current query |

Test added: `DocQueriesTest.legsNameTheirTracksWithoutTheGraph`.

## Round 3 (head `c0ecb26`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | With national DOC, planning ran on the main thread: every tap recomputed every leg twice (map and Plan page), and each leg end projected onto every line. Snapping a tap and naming a saved route did the same | Valid, measured | `PlanLegs` routes legs on `Dispatchers.Default` through one cache shared by the map and the page, and only new legs are routed. Snap candidates are filtered by line bounds (an additive `candidates` parameter on the shared `RoutePlanner.leg`). Naming uses the bounds-filtered `near()`. On the emulator, 9 legs went from 3.4–3.7 s (twice per tap, on the main thread) to 22–55 ms in the background, one added point to ≤ 7 ms, and a snap from 129–226 ms to ≤ 1.3 ms |
| 2 | Low | `ReleaseSources` cached parsed sources by `Layer` object identity, so every refresh kept another copy | Valid | Keyed on release, layer and cell-index hash, keeping only the latest release |

Tests added: candidates and leg caching in `DocQueriesTest`, and identity keying in `MapCreditsTest`. `DocScaleTest.measurePlanning` gives the timings above.

## Round 4 (head `9eb7792`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | Commit `9eb7792` emptied `docs/release-map.md`: an edit script reopened the file for writing before reading it | Valid | Restored from `1115bd0` with the intended edits: `nz8` measurements, attribution, area outlines, planning rows |
| 2 | Low | Sources & licences dropped the DOC snapshot date for national data | Valid | The date line shows for national and demo data alike |
| 3 | Low | `OfflineMapSmokeTest` counted basemap features as evidence of DOC rendering | Valid | `RenderProbe.renderedFeatureCount` takes layers; the test counts only `doc-track`, `doc-hut` and `doc-campsite` |

Round 4 is the last round allowed. Its three findings are fixed and were not re-reviewed.
