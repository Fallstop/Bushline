# Offline tiles, idle and recovery: review ledger

Review loop for [offline-idle.md](offline-idle.md). Reviewers run as Claude Opus 5.5 at high effort. They do not edit, and each round reviews the branch diff against `main`.

## Round 1 (head `0654a7c`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | OkHttp's cache key includes the URL fragment, so the reload generation refetched every tile over the network and filled `live-tiles` with duplicates. The doc said otherwise | Valid; checked against OkHttp 4.12 by the reviewer | The interceptor strips the fragment before OkHttp. A test checks that `…#1` is a cache hit. The doc is corrected |
| 2 | Medium | The reload fired on INTERNET without VALIDATED. A captive portal spent it, the misses then threw (the original bug), and no second reload followed | Valid | The reload waits for VALIDATED. A failed fetch while the network is up is answered as an empty tile, so the map still idles |
| 3 | Low | A build without an origin counted every uncovered tile as a miss with the network up, so each capability change reloaded the style in a loop | Valid | A miss arms a reload only while the network is down. A test covers it |
| 4 | Low | The linked ledger did not exist | Valid | This file |

## Round 2 (head `36708c9`, after merging main)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | After a reload, tiles MapLibre had cached under an earlier generation's URLs could not be shown offline: offline misses never asked the HTTP cache | Valid | Offline, the interceptor asks the HTTP cache with `FORCE_CACHE` first. A test covers a cached tile requested with a new fragment while offline |
| 2 | Low | `OfflineMapSmokeTest` could race the start-up release refresh in a build with an origin, so the no-release check was flaky or silently skipped | Valid | The notice is checked only in a build without an origin, and the doc says why |
| 3 | Low | Comments said OkHttp drops the fragment, which round 1 had disproved, and test lines asserted only OkHttp's URL parsing | Valid | Comments corrected; those lines removed (`TileClientTest` covers the cache key) |
| 4 | Low | Miss reports and the reconnect check were unordered: a miss could be lost, or flagged just after the callback and then wait hours for an unrelated capability change | Valid | Reloads follow a return of the network only (not validated → validated). Failed fetches arm a reload. A down-network miss seen just after the return reloads at once |

## Round 3 (head `f04bb2e`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Low | A switch from one validated network to another (Wi-Fi to mobile) never counted as a return, because Android sends no `onLost` first. Tiles that failed on the dying Wi-Fi then stayed empty | Valid | `TileRuntime` remembers which network was validated; validation of a different one is a return |
| 2 | Low | The interceptor read the network state twice, so a network returning mid-request could leave an empty tile unreported | Valid | Read once per request and passed to `offlineMiss` |

## Round 4 (head `dd61f46`, the last round)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | `fetch` caught only failures before the headers. A body cut off midway failed later, in `decoded` or in MapLibre's own read, down the original failure path: no idle, and no miss reported | Valid | `fetch` reads the body inside its guard. `aBodyCutOffMidwayIsAnEmptyTileToo` uses `DISCONNECT_DURING_RESPONSE_BODY` |
| 2 | Low | The offline decision still read the network a second time (`online()`), after the installed-area lookup | Valid | `online` now means "an origin is configured". The decision and the report both use the single read |

Round 4 was the last round allowed. Its findings are fixed and were not re-reviewed.

## After round 4: merge of main with W8 (elevation)

Not reviewed again: the round limit was reached. Merge resolutions:
- `LayerSources.sourceJson` takes both the DEM flag and the reload generation.
- `TileRuntime` keeps both `reloadIfMissed` and W8's `http`.
- `MapHost` keeps the off-main-thread user-layer effect and W8's profile marker.

The lead's three questions are answered in [offline-idle.md](offline-idle.md), "Elevation (W8) after the merge". Tests added: `ReliefTest.aReloadGenerationReachesBothDemSources` and `TileClientTest.liveRasterTilesAreStoredOnceAndAnsweredFromTheCache`.
