# Offline areas review ledger

The sloop loop for [offline-areas.md](offline-areas.md). Reviewers never edit. Each round is a new delegate; per the user's decision of 2026-11-03, rounds use Claude Opus 5.5 at high effort, not GPT-6.1 Sol.

## Round 1 (2026-11-03, branch at `e9eeb33`)

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Medium | A stale message ("Connection lost; will retry") turned a later user Pause into a red "Failed" row; waiting notes were never shown | Valid | Split into *failures* (stopped, needs the user) and *notes* (wanted, will start by itself); both cleared when a transfer starts; Failed only with a failure from this run; notes shown in the Starting and Waiting text |
| 2 | Medium | Stopping the job from Android's task manager was treated as a system stop and restarted on the next app open | Valid | `onStopJob` checks `STOP_REASON_USER`, pauses everything and returns false |
| 3 | Medium | The frame could follow a taller sheet inset one frame before the detent changed, shrinking the area | Plausible (not observed) | The frame stops following once the inset grows past 45% of the screen after having been Peek-sized; the opening transition from a taller page still follows |
| 4 | Medium | The update offer counted a replaced cell twice ("changes 6 map files" for 3 cells) | Valid | Count new archives in the plan that the receipt lacks; test now asserts 3 |
| 5 | Low–medium | Download used the newest frame, not the one the button's size was quoted for | Valid | `QuoteUi` carries its ring; confirm uses it |
| 6 | Low | A queued area was dropped (`wanted = false`) if prepared before the release loaded | Valid | Keeps wanting with a "Waiting for the map server" note; a release update pumps again; the queue skips areas that cannot start yet |
| 7 | Low | A transfer could start with a job host that Android had already stopped | Valid | `Running` records its host; detach pauses the transfer for that host both at once and in the worker command |
| 8 | Low | The progress callback read the worker's records map from the transfer thread | Valid | The running name is a volatile field on `Running`, updated on rename |
| 9 | Low | A full disk mid-write (an `IOException`) was retried forever as "connection lost" | Valid | With under 32 MiB free, it stops with "Not enough free space" |
| 10 | Low | "Frees X" ignored archives pinned by pending downloads; page totals counted unfinished downloads | Valid | Pending-job hashes count as kept; headers use installed-only bytes |
| 11 | Low | A bottom corner could be dragged under the sheet and not grabbed again | Valid | Corners are confined above the sheet's credit row |
| 12 | Low | Downloads do not resume after a reboot until the app is opened, though the copy implied they would | Valid | Copy says so ("after the phone restarts, open Bushline to continue"); listed in open issues. The job is not persisted: that needs `RECEIVE_BOOT_COMPLETED` and a reboot test |
| 13 | Low | Corner handles had no TalkBack action | Valid | The frame offers "Make area larger" and "Make area smaller" custom actions |

## Round 2 (2026-11-03, branch at `b5fa950`, rebased onto W1)

No round 1 fix was re-reported.

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Medium | A queued area (no store job yet) paused before its turn lost every control: no Resume, just Delete | Valid | Such an area shows as Paused with Resume and Discard; resuming prepares it as usual |
| 2 | Medium | The corner drag captured `reach` at gesture start, so the sheet settling or rising made the frame jump or slip under the sheet | Valid | The handler reads the current reach through `rememberUpdatedState` |
| 3 | Medium–low | An HTTP 5xx or 429 from the server or tunnel stopped the download for good as "Download failed" | Valid | Treated like a lost connection: stays wanted, job finishes with reschedule for backoff; 404 and integrity failures stay terminal |
| 4 | Low–medium | "Frees X" counted the area's own pending update as keeping its archives, and said "shared" for areas never installed | Valid | The area's own job is excluded; a not-yet-installed area says it removes what has downloaded so far |
| 5 | Low–medium | Layers with a national overview never read "none here", so an aerial chip with no cells offered just the coarse overview | Valid | Empty means no cells in the area |
| 6 | Low | The job could sit idle indefinitely when nothing could start (release not loaded) | Valid | With nothing startable the job finishes, rescheduling while areas still wait |
| 7 | Low | A failed update prepare had already cleared `updateRequested`, so Retry did nothing | Valid | Cleared only after the store job exists; the revision counter still advances first |

## Round 3 (2026-11-03, branch at `2eab543`)

No round 1 or 2 fix was re-reported.

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Medium | After toggling any chip, a layer that later read "none here" stayed selected and downloaded its national overview, unseen | Valid | Selection is always intersected with the layers that have cells in the frame (OSM stays required) |
| 2 | Medium–low | A persistent 5xx kept retrying one area forever, stalling the queue behind it, and said "Connection lost" while online | Valid | Server errors read "Map server busy; will retry"; after 3 in a row the area stops with "The map server is having trouble" and the queue moves on; Resume resets the count |
| 3 | Low | A second tap on Download while the page animated away created a duplicate area and popped Offline maps too | Valid | `confirm` takes the draft atomically and reports whether it did; the page goes back only on the accepted tap |
| 4 | Low | The 404 message told an installed area's failed update to "download the area again" | Valid | Updates get "This update is no longer on the server. Discard it to get the latest one." |
| 5 | Low | The row could show "Update · 0 B" | Valid | Shows "Update" when nothing needs downloading, like the area page |

## Round 4 (2026-11-03, branch at `ba56c80`)

The round 3 fixes were confirmed as described. Round 4 is the last allowed by the loop, so the loop stops here with these findings fixed, but without a clean round.

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Medium | After repeated retries the scheduler's exponential backoff could hold a pending job for hours; Resume or reopening the app did nothing | Valid | A user Resume or app start replaces a pending job (only when none is attached in this process) so it can start now |
| 2 | Medium–low | A 404 for a dropped release did not refresh metadata, so the advised Discard → Update hit the same 404 | Valid | A 404 failure, and Discard after one, refresh the release; offers recompute when it changes |
| 3 | Low–medium | The server-error count ignored progress, so three spread-out 502s stopped a download that was advancing | Valid | A run that made durable progress clears the count |
| 4 | Low | Discard landing as an install completed could delete the record and leave an invisible installed receipt; an unreadable record had the same effect | Valid | `exclusive` re-reads the store after joining the transfer. At start, installed receipts without a record are adopted as "Offline area", framed by their cells; job-only orphans are discarded. Covered in `AreaUpdateTest` |
| 5 | Low | An update requested but not yet prepared still showed its offer | Valid | The offer is hidden while `updateRequested` |

## Outcome

Four rounds, 30 findings, all fixed: 1 judged plausible (round 1 #3) and the rest valid. Round 1 #12 was fixed in copy and the open issues rather than code. No round came back clean, so the loop ended at the four-round limit.

# Demo pack retirement (branch `t3/retire-pack`)

## Retirement round 1 (2026-11-03, branch at `164dc4c`)

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Medium | Without DOC data (now the normal state before a first release), search said "Nothing called …", and Layers offered DOC toggles that did nothing | Valid | Search says DOC tracks and huts aren't on this phone yet. Layers adds the same note above its toggles, which stay so the choice applies once data arrives |
| 2 | Medium (test) | The smoke test's DOC check read `graph.doc` once, racing the stored-snapshot load and the style rebuild, and on a clean device nothing proved DOC draws offline | Valid | New `DocOfflineRenderTest` composes the real `MapHost` with a local DOC fixture, no release and MapLibre offline, and polls until features draw. The smoke test checks only the "no map" state. It no longer moves the map, so the pre-existing "never became idle" failure with a stored release no longer shows; that failure is not fixed |
| 3 | Low | CI still restores the retired fixture | Not valid | Shared `RealFixtureTest` still reads `data/anchorage` when present, and CI is W4's |
| 4 | Low | Stale wording about packs in `data_extraction_rules.xml`, `release-map.md`, `doc-national.md`, `native-foundation.md` | Valid | Comment rewritten; the doc passages are marked superseded with a link to the retirement section |

## Retirement round 2 (2026-11-03, branch at `5e863c9`)

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Low | The new "not on this phone yet" wording also showed while a stored DOC snapshot was still loading | Valid | `DocRepository.checked` (true once the stored snapshot has been looked for) is exposed as `AppGraph.docChecked`; nothing is said until it is set |
| 2 | Low | "They arrive with the map" is untrue for a build without a server or a release without a DOC dataset | Valid | One helper, `docMissing(doc)`, picks the reason: no server in this build, no release yet, release has no DOC dataset, or not downloaded yet (retried on refresh). Search and Layers use it with their own `doc` |
| 3 | Low | `RetiredPackTest` overwrote the app's real saved camera | Valid | The original camera is restored, or removed if there was none |
| 4 | Low (test) | `DocRepositoryTest` slept 500 ms instead of waiting for the stored load | Valid | Waits on `checked` |
| 5 | Low (test/docs) | The smoke test passed silently on a device with a stored release; two docs still said the retirement was pending | Valid | `assumeTrue` skips it there; both doc lines point to the retirement section |

While verifying these, `DocOfflineRenderTest` failed consistently. In a Compose UI test, recomposition advances only when the test synchronises, and `RenderProbe`'s own polling does not, so `MapHost`'s DOC effect could stay unapplied. The earlier pass was timing. The test now polls inside `rule.waitUntil` and passed 4 of 4 runs, then within the 27-test device run.

## Retirement round 3 (2026-11-03, branch at `9cd251d`)

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Low | `docMissing` could show a wrong interim reason before the stored release loaded, and could briefly call present DOC data missing because the page's `doc` and `checked` arrive by different routes | Valid | Silent until both the stored DOC check and the stored release load (`tiles.loaded`) are done. Either the page's `doc` or `graph.doc` being present counts as present |

## Retirement round 4 (2026-11-03, rebased onto W4 at `4dadc36`, branch at `afa2730`)

The reviewer confirmed the rebase kept all of W4's build configuration, found no R8 keep rules or `simpleName` fallbacks pointing at removed code, and judged the round 1–3 fixes complete.

| # | Severity | Finding | Verdict | Action |
| --- | --- | --- | --- | --- |
| 1 | Low | `ImageryFixtures.manifest(...)` had no callers left and still wrote the retired imagery schema | Valid | Removed; `archive(...)` stays for the PMTiles and tile client tests |
| 2 | Low | `native-foundation.md`'s Commands block still listed `fetch-fixture.sh` as a build step; W4's ledger row #7 still looked open | Valid | The command is marked optional (only shared `RealFixtureTest` uses it); row #7 is marked resolved |

## Retirement outcome

Four rounds with 4, 5, 1 and 2 findings: 11 fixed and 1 judged invalid (round 1 #3, which kept the CI fixture step; it was later removed at the lead's request after W4 merged). Round 4 found nothing above low severity. The loop ended at its four-round limit.
