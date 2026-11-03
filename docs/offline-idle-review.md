# Offline tiles, idle and recovery: review ledger

Review loop for [offline-idle.md](offline-idle.md). Reviewers run as Claude Opus 5.5 at high effort. They do not edit, and each round reviews the branch diff against `main`.

## Round 1 (head `0654a7c`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | OkHttp's cache key includes the URL fragment, so the reload generation refetched every tile over the network and filled `live-tiles` with duplicates. The doc said otherwise | Valid; checked against OkHttp 4.12 by the reviewer | The interceptor strips the fragment before OkHttp. A test checks that `…#1` is a cache hit. The doc is corrected |
| 2 | Medium | The reload fired on INTERNET without VALIDATED. A captive portal spent it, the misses then threw (the original bug), and no second reload followed | Valid | The reload waits for VALIDATED. A failed fetch while the network is up is answered as an empty tile, so the map still idles |
| 3 | Low | A build without an origin counted every uncovered tile as a miss with the network up, so each capability change reloaded the style in a loop | Valid | A miss arms a reload only while the network is down. A test covers it |
| 4 | Low | The linked ledger did not exist | Valid | This file |
