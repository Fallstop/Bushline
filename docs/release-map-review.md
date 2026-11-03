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
