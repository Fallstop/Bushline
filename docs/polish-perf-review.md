# W9 polish and performance: review ledger

Reviews run with Opus 5.5 at high effort, one new delegate per round; reviewers never edit. Branch `t3/polish-perf`.

## Round 1

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| F1 | Medium | A style reload reused the remembered slim DOC paths; if Android cleared `cacheDir` meanwhile, DOC vanished until restart | Fixed: each style checks the copies exist (on IO) and asks for them again if not; copies carry a generation so a rewrite of the same paths is applied. Checking before applying delayed DOC by 440–530 ms after the style (measured), so the check now runs after applying. Cold launch with the copies deleted: rewritten in 824 ms (debug) and drawn |
| F2 | Medium/Low | `settledMap` could be overtaken by a release refresh restyling the map mid-test | Fixed: `TileRuntime.refreshDone` and `MapBridge.restyling`; tests wait for both |
| F3 | Low | "Off the path to the map" overstated: every tile request still waits on the area latch | Fixed in docs/performance.md: the style and DOC no longer wait, tiles still do |
| F4 | Low | `stored!!` read twice across threads in MapHost | Fixed: copied to a local first |
| F5 | Low | 866 junctions against 464 qualifying ends unexplained; 8–12 m band near background | Fixed in docs: an end can meet several records; caveat added |
| F6 | Low | 75 m hut snap moves the hut's point, so routes stop short of huts and could attach a hut to a track across a stream | Not changed: the request specified snapping the waypoint with the hut as label. Trade-off and the alternative recorded in docs/performance.md |
| F7 | Low | Docs pointed to a missing MapLibre subsection; the probe was uncommitted | Fixed: matrix written up, probe committed |
| F8 | Low | Aerial README said the sources were not upsampled; the Tasman tiles are 0.226 m texels from a 0.25 m survey | Fixed: per-tile ground size stated |

## Round 2

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| R2-1 | Medium | The `complete` marker can outlive a data file Android cleared, so `prepare` returned the same missing paths and `applyDoc` asked again forever | Fixed: a copy counts as complete only if every file exists; at most one rewrite per snapshot; `DocMapFilesTest.aCopyTheSystemClearedIsWrittenAgainDespiteItsMarker` |
| R2-2 | Low | 866 junction links: 356 duplicated joins the vertex rule had already made, and only 11 came from ends meeting several records | Fixed: ends already joined to a record at a vertex are skipped; 510 links; docs restated with a back-to-back build timing |
| R2-3 | Low | `TileHttpHookTest` installed its counting client before waiting for the app's style | Fixed: installed after `settledMap` |
| R2-4 | Low | A leg still routing when the plan closed could re-adopt the released graph | Fixed: `PlanLegs` refuses a graph it was told to forget (held weakly) |

## Round 3

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| R3-1 | Low/Medium | The one-rewrite-per-snapshot cap blocked recovery from a second cache clear in the same process | Fixed: a rewrite is asked for only from a generation whose files were all there, so consecutive failed rewrites stop and later clears still recover |
| R3-2 | Low | Every style load waited for the IO existence check before `map = m` and `restyling = false` | Fixed: the restyle applies the copies synchronously; only the `(style, docFiles)` effect checks they exist |
| R3-3 | Low | Graph rebuild time quoted three ways; "about 70 MB" against a 48–75 MiB table | Fixed: timings named by host and build; range quoted. Also `PlanLegs.forget` keeps the last released graph when called twice (reviewer's nit) |

## Round 4 (final)

No high or medium findings; the reviewer found no correctness or threading issues left.

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| L1 | Low | The benchmark DOC row quoted the round 1 timing, not the final code's | Fixed: final code 725–1,627 ms, `doc.onMap` within 2 ms of `style.loaded` |
| L2 | Low | `AerialArea.served` counted resolve calls, so the memory test could pass having drawn nothing | Fixed: counts only tiles answered with data |
| L3 | Low | `MapMemoryProbe` did not check the basemap's layer was in the release | Fixed: skips by assumption when it is not |

Stopped after four rounds, as planned.
