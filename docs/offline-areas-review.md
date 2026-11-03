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
