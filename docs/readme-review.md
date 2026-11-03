# README and screenshots review (W10)

Branch `t3/readme-shots`. Each round is a fresh Opus 5.5 (high) reviewer that does not edit. Findings and what was done with them are kept below.

## Round 1 (commit `a913802`)

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | M | README implied Gradle reads `.env` | Fixed: says it doesn't; shows sourcing `.env` and passing `-P`, or `~/.gradle/gradle.properties` |
| 2 | M | No safety limit: following, recording and the compass are untested on a real walk | Fixed: "Not field-tested" limit, with what is still unmeasured |
| 3 | M | "All raster layers are AVIF" contradicted lossless WebP elevation | Fixed |
| 4 | M | Measurements predate W5/W7/W8; "Play download" overstated; "holds 120 Hz" on aerial overstated | Fixed: dated as a baseline before those merges, bundletool estimate, p99 per basemap. `release.md:49` still says 20.9 MB (W4's doc), passed to the lead |
| 5 | L | DOC counts were source features, not published | Fixed: 3,257 / 953 / 327 |
| 6 | L | Track pages don't show facilities or NZTM | Fixed |
| 7 | L | Coverage numbers not in the linked docs; `coverage-progress.md` stops at `nz7`; `nationwide-sources.md:12` stale | README now quotes `nz10`'s own layer metadata (1,707 cells, up to 87,600 km², as the Layers page shows). Updating the steward's docs is passed to the lead |
| 8 | L | Profile shot cut off the route title | Fixed: re-shot with the title, marker and chart visible |
| 9 | L | Layers shot: "whole country" OSM copy, no credit line, washed aerial preview | Re-shot at a lower sheet height on aerial: credit line visible, aerial facts shown. The "whole country" copy in `map/LayerFacts.kt` is app copy, passed to the lead |
| 10 | L | Library's 20.6 MB area vs the chooser's 145.2 MB looked like the same area | Offline shot re-taken: the stored area is outlined inside the new frame, with Topo50 and OSM "on phone" |
| 11 | L | Dark status-bar icons over aerial; fixed emulator heading | Heading noted under the screenshots. Status-bar contrast over aerial is app behaviour, passed to the lead |
| 12 | L | Temporary workers.dev link promoted in a production README | Link removed; the README points at `imagery-explorer.md` |

Also during round 1, `2026.11-nz10` (national elevation, 459 cells) was published. Shots 3, 4, 6 and 8 were re-taken on it, and the README's elevation row and limits were updated.
