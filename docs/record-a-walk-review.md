# Record a walk: review ledger

Branch `t3/record-a-walk`, 2026-11-10. The feature is described in [alidade-design.md](alidade-design.md#recording-without-a-route). Each round was a fresh read-only review by Opus 5.5 at high effort. The reviewer never edited; the author judged each finding.

## Round 1

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | medium | After resume, a walk with no route took the position from before the pause as current: a green "Recording" within 30 s, or a false "No recent position" after a longer pause or recovery | Fixed: `RecordingUi.awaitingFix`, set on start and resume and cleared by the next recorded position; test |
| 2 | medium | The trail was copied on every position, in following too | Fixed: only a walk with no route builds its trail. The remaining copy per position grows with the walk's length; not measured on a phone |
| 3 | low | Starting centred the map on any last position, however old | Fixed (also found on the emulator): centres only on a position 30 s old or newer, else on the next one. The shared rule also stops Show my position jumping to an old position |
| 4 | low | A double tap sent two starts; the one that found nothing stopped location for the walk that started | Fixed: `TrackingService` finishes on an empty start only when nothing is attached and no other start is waiting; device test |
| 5 | low | Four tiles on Home differ in height when a label wraps | Fixed: the row takes the tallest tile's height |
| 6 | low | The live start time was a different clock reading from the journal's | Fixed: the recorder exposes its start record's time |
| 7 | low | Test gaps: resume, old-format journals, double start | Fixed: three tests, the journal one with hand-written JSON frames |
| 8 | nit | An older build installed mid-walk can't recover a walk with no route (it requires a section) | Accepted: only a rollback during a walk; the walk stays listed |
| 9 | nit | A Follow page's preview line can show during a walk with no route | Intended: it is the page being looked at |
| 10 | nit | The naming callback held the view model | Fixed |
| 11, 12 | nit | A comment restating code; import order | Fixed |

## Round 2

No high or medium findings; every round 1 fix was confirmed.

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | low | A second tap after the first start had begun could end that walk and start an empty one | Fixed: a start never replaces an active or paused recording; test |
| 2 | low | A name from a position up to ten minutes old could be a drive away; with no name there, the first recorded position was never tried | Fixed: named from a current position, else from the first recorded one |
| 3 | low | A centring request left waiting could move the map long after the walk ended | Fixed: cleared on End walk |
| 4 | nit | Two test names promised more than they checked | Fixed: renamed, and a test for the Position button hiding |
| 5 | nit | The notification's clock counts wall time, the panel boot time | Accepted: they differ only if the phone's clock is changed mid-walk |
| 6 | nit | The design doc said the trail is always drawn | Fixed |
| 7 | nit | A fully qualified type name | Fixed |

## Round 3

No high or medium findings; the round 2 fixes were confirmed, with no threading, journal or following regressions.

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | low | If the pointer write failed after the journal was created, the store kept an active recorder that the new start guard then treated as a walk underway, blocking every later start | Fixed: the recorder is held only once the pointer is written; on failure it is closed and its empty journal removed; test |
| 2 | low | A walk's centring request survived an End from the notification, a failure or a refused start | Fixed: it fires only while a walk is active and is dropped once the walk is not |
| 3 | nit | No test of a start asked while a recovered walk waits, paused | Fixed: test (the journal is untouched and the walk resumes) |
| 4 | nit | Naming reads DOC data once, at the first position; if it is still loading the day stands | Accepted and documented: the walk can be renamed |
| 5 | nit | The design doc understated when the first recorded position names a walk | Fixed |
| 6 | nit | Qualified names in a new test | Fixed |

## Round 4

No high or medium findings; nothing blocking a merge.

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | low | The walk's centring request was only dropped when a position arrived, so ending a walk before any position left it waiting for a later walk or follow | Fixed: dropped by the session state itself, and when following starts |
| 2 | low | With an earlier walk's summary still showing, a position update before the new walk started dropped the request | Fixed: only a state other than the one showing when Record was pressed counts |
| 3 | nit | A journal whose start record couldn't be written stayed on disk (never listed) | Fixed: removed |
| 4 | nit | Import order | Fixed |
