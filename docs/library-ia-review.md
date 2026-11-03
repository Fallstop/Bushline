# Library and navigation (W7): review ledger

Reviews by Claude Opus 5.5 at high effort, read-only. Each round is a fresh reviewer.

## Round 1 (reviewed `3f77a25`, with GPX import merged during the review at `bab38b9`)

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | List rows had no key, so an open "⋯" menu or a rename could move to another item when the order changed (Nearby with a moving map, a walk finishing, an import) | Valid | Rows are wrapped in `key(id)` in the Library lists and Your layers |
| 2 | Medium | The undo bar sat in the page header and could be scrolled out of sight while the 6 s ran | Valid, fixed differently | The deleted row turns into its own "Deleted … Undo" row in place. Every deletion is deferred until the undo passes, so nothing is removed meanwhile |
| 3 | Medium | The fixed 6 s undo ignored Android's accessibility timeout | Valid | `calculateRecommendedTimeoutMillis` applies "Time to take action" (and round 2 #1 covers screen readers) |
| 4 | Low | A configuration change finishes a pending delete at once | Valid, accepted | Rotation, dark mode and density are handled in place (`configChanges`). Locale and font-scale changes are rare mid-delete; recorded in `library-ia.md` |
| 5 | Low | Sample walks wrote fixes as `isMock = false` from `"gps"`, so a renamed one looked like a real recording | Valid | Written as `isMock = true` from `"sample"` |
| 6 | Low | Lists rebuilt every item, flattening every walk's fixes, on each keystroke or detent change | Valid | Items are remembered per library, walks, centre and kind (Library lists and Home) |
| 7 | Low | No tests for walk deletion, layer deletion, walk rename or the undo holder | Valid | `UndoStateTest`, `RenameWalkTest`, and a device test that a deleted walk keeps its journal until the undo passes. The place test now checks deferral and commit. Layers were missed here and added in round 2 #2 |

## Round 2 (reviewed `216473e`)

The reviewer confirmed round 1 #1, #2, #4 and #5, that commits after leaving the page still run (the library store is app-scoped and serial), and that attribution is intact.

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | `calculateRecommendedTimeoutMillis` only applies "Time to take action"; TalkBack users lose focus on delete and still had 6 s | Valid | With touch exploration on there is no timer: the undo waits for leaving the page or the next deletion |
| 2 | Medium | Round 1 #7 left layer deletion untested | Valid | Device test: delete switches the layer off without removing it, Undo switches it back on, the commit removes it once |
| 3 | Low | A walk name saved on focus loss could land after the walk's deletion and leave a stray `.title`; the same order could bring back a just-deleted route or place | Valid | `renameWalk` needs the journal to exist; `DeleteRow` clears focus before deleting so the save lands first. Unit test for rename after delete |
| 4 | Low | "here" and Nearby used the bounding box, so a loop's whole valley counted as on it | Valid | Distance is to the nearest point on the route or walk line, with a unit test using a loop. Round 3 #1 and #4 fixed its cost and imported-route gaps |
| 5 | Low | Home search still rebuilt every item per keystroke | Valid | Remembered like the short list |
| 6 | Low | If the generated notices failed to read, the MapLibre and Noto Sans notices (no longer on the credits half) disappeared too | Valid | The bundled notices and font licence always show; only the generated list depends on the file |
| 7 | Low | `afterImport` from one Library list stacked another list on it | Valid | It returns to the Library before opening the list. Unit test |
| 8 | Low | `release-map.md` still described the separate Sources & licences page | Valid | Updated to About Bushline |
| — | Gap | No test for finishing a delete by leaving the page, or with the row searched out of view | Valid | Device test covers both |

## Round 3 (reviewed `53af218`)

The reviewer confirmed round 2 #2, #3, #5 to #8 and the gap tests, that attribution is intact, and that the seeder cannot overwrite a library before it loads.

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Medium | Line distances ran on the main thread at the end of every pan: walk items rebuilt per centre, projection run twice in Nearby and again per keystroke, walk totals summed every fix per recomposition | Valid | Items are built once per library change, without the centre. One id → metres map per centre serves sorting, "away" and Home. Only items whose box is within 25 km are projected onto their line; further ones use the box distance (never more than the line), refined in round 4. Lengths are kept on the item and totals are remembered. Not measured on a device with a large library |
| 2 | Medium | With a screen reader there is no timer, so a pending delete in a backgrounded app that Android kills comes back | Valid | A pending delete also finishes when the app stops (`ON_STOP`) |
| 3 | Low | Design docs still described only the timed undo | Valid | `alidade-design.md` and `library-ia.md` describe the screen-reader rule and finishing on stop |
| 4 | Low | An imported route's gap between parts counted as line for Nearby and "here" | Valid | Route lines are split at gap legs (`RoutePlanner.parts`). Unit test |
| — | Gap | The screen-reader branch could not be tested | Valid | `LocalScreenReader` lets a test turn it on; the device test checks nothing commits after 60 s and that leaving commits |

## Round 4 (reviewed `2a8d9ad`, final round)

The reviewer confirmed the round 3 fixes: items without the centre, one distance map per resting camera, totals, place bearings, imported gaps, finishing on stop and `LocalScreenReader`.

| # | Severity | Finding | Verdict | Resolution |
| --- | --- | --- | --- | --- |
| 1 | Low | Beyond 25 km the box distance could understate a long route badly (a 140 km diagonal shown 30 km away while its line is about 90 km off) | Valid | The box stands in only when its diagonal is under a tenth of its distance; otherwise the line is measured. Unit test with a long diagonal route |
| 2 | Low | Route lines were rebuilt from legs on every library change instead of using the route's cached line | Valid | A single-part route reuses `SavedRoute.line`; only routes with imported gaps are split |
| 3 | Low | Finishing a pending delete when the app stops had no test | Valid | Device test with a lifecycle owner the test controls: the delete waits under a screen reader, then goes through on stop |

The loop stops here: four rounds is the limit. Round 4 had no High or Medium findings, and its three Low ones are fixed above. No fifth review was run, so these last fixes have been tested but not re-reviewed.
