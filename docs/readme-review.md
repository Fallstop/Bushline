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

## Round 2 (commit `05cc10d`)

Round 1's fixes were verified.

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | M | The local tile server path doesn't work from a clone: the fixture inputs are untracked, and emulators need `adb reverse` | Fixed: the cargo block is gone; the README says the store isn't in the repo, mentions `adb reverse` and links `tile-server.md` |
| 2 | M | The elevation builder and its lock are only on the unmerged `t3/national-coverage` | Fixed: the README says so. Merge order passed to the lead |
| 3 | M | "Cold start 276 ms" read as "ready"; the 7.3 MB figure sat outside the baseline caveat | Fixed: "to first frame", with the 3.4–6.6 s DOC follow-up stated; bundletool moved under the same baseline |
| 4 | L | Elevation called national while its re-check is pending | Fixed: added a limit |
| 5 | L | 05-library ruler labels 1.25 km as "1.3 km" (`Units.kt` rounding) | Re-shot at a 2 km step. The app bug is passed to the lead |
| 6 | L | 06-offline-area: a hard aerial/satellite seam inside the frame | Re-shot west of the coast, all inside aerial coverage. Sizes are now quoted for every layer; the stored area is still outlined |
| 7 | L | 04-elevation-profile: x-axis labels clipped under the gesture bar | Accepted: the chart is the bottom of a Full sheet, so it can't scroll further. App layout issue, passed to the lead |
| 8 | L | No limit about tides, closures or DOC alerts; shot 02 crosses the Torrent Bay estuary | Fixed: added "Routes don't know about tides, closures or DOC alerts" to the limits |
