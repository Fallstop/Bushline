# W11 review ledger (first run and accessibility)

Reviews of branch `t3/first-run` by Opus 5.5 at high effort, read-only. Each round reviews the whole diff from `88b3feb`. The design is in [alidade-design.md](alidade-design.md#first-run-and-edge-states) and the audit in [accessibility.md](accessibility.md).

## Round 1 (diff to `916a9b6`): 19 findings, all accepted

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | Medium | Status slip live region: the text node was unmerged (may never announce), and a stale fix's age would be re-announced every 2 s | Fixed: the slip is one merged node whose live region speaks `StatusLine.speech`, a steady sentence; the visible text is hidden from accessibility services |
| 2 | Medium | A dismissed first dialog was taken as "Android won't ask again" | Fixed: `Refusals` needs a second quiet refusal, or one after a denial; host-tested |
| 3 | Medium | "Online" used INTERNET, not VALIDATED, so a captive portal read as a server fault | Fixed: `NetStatus.online` and the server-down decision use VALIDATED; the tile client's own policy is unchanged |
| 4 | Medium-low | `serverDown` never cleared by itself and was set by parse and verify errors | Fixed: only I/O (now including HTTP non-200, as an `IOException` from `MetadataClient`) on a validated network counts. While down, the release check is retried after 1, 2, 4… minutes, up to 15 |
| 5 | Medium-low | A network return during the first release check was lost | Fixed: remembered and checked again after the first check |
| 6 | Medium | Killing Bushline before leaving the welcome meant it was never shown, since the camera is saved within a second | Fixed: `welcomed` is written at first start (true only for installs with a saved camera) and the page shows until it is left; host-tested |
| 7 | Medium | Welcome claimed aerial photos for all of NZ (about 31% in `nz10`) | Fixed: "…with aerial photos for a growing share of it"; the legend no longer lists aerial as given |
| 8 | Medium | "Bushline doesn't upload it" ignored that live tiles around you come from the server | Fixed: "Bushline never sends it unless you share it. Map tiles for where you look still come from its server unless you downloaded them." |
| 9 | Low-medium | No-map text implied one connection gives an offline map of NZ | Fixed: says a connection fetches the map, then download areas for where you'll be without signal |
| 10 | Low | Repeated Try again queued overlapping checks and the `checking` flag cleared early | Fixed: one check at a time; taps during a check join it |
| 11 | Low | A fresh install showed "No map on this phone yet" before the first check started | Fixed: `checking` starts true when a server is configured |
| 12 | Low | The once-per-launch notification ask was used up by "Not now", and Resume through the question never asked | Fixed: marked only when actually launched; Resume asks too |
| 13 | Low | `blocked` cleared only on a precise grant, so a reset in Settings could loop to Settings | Fixed: any return from app Settings clears it; the next quiet refusal re-establishes it |
| 14 | Medium (tests) | No tests for the welcome and refusal logic; runner KDoc wrong | Fixed: `AskingTest` (5 cases); KDoc corrected |
| 15 | Low | Audit test and doc overclaimed: composition order is not TalkBack's, only same-node duplicates are caught, 100% only | Fixed: doc says what it checks; the audit now also walks every page at 200% |
| 16 | Low | The handle's touch-target exemption hid any size | Fixed: the handle is asserted at ≥ 30 dp tall and ≥ 48 dp wide |
| 17 | Low | `NavRow` lost its KDoc to `RowText`; a blank subtitle gave "12 km · " | Fixed |
| 18 | Low | `accessibility.md` linked this ledger before it existed | Fixed: this file |
| 19 | Low | Finding 20's evidence (a framed route) tested the camera, not Compose | Fixed: doc says Compose follows the system scale by design and was not measured separately |

## Round 2 (diff to `7628451`): 5 findings, all accepted; all 19 round-1 fixes confirmed

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | Medium | A timeout on a weak but validated cellular link still blamed the server ("Your connection works…"); a local metadata write failure counted as I/O | Fixed: both texts now say the signal may be weak or the server busy, without claiming the connection works; `MetadataClient` reports a failed snapshot write as a local error, which no longer counts as the server being down |
| 2 | Medium-low | The welcome sentence sat in the header's two-line facts slot, so 115–130% text could cut off the aerial qualifier | Fixed: it is body text under the header |
| 3 | Low | The first release check was not the tracked in-flight check, so a refresh during it ran a second one | Fixed: the first check is registered as `checkJob` |
| 4 | Low | A dismissed precise-upgrade dialog was taken as final | Measured on the device: dismissing it leaves fine location without `USER_FIXED`, so the second quiet upgrade refusal is the final one; host test added |
| 5 | Low | A no-op test assertion, a KDoc still claiming TalkBack order, and an unmeasured "takes a few seconds" | Fixed: assertion removed, KDoc says composition order, timing clause dropped |

## Round 3 (diff to `f7ff816`, then `bfe25f5` with main merged): 5 findings, all accepted

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | Medium | Registering the first check as `checkJob` made the retry after a network return during it find that very job active and do nothing, breaking round 1's #5 | Fixed: the first check frees the slot before the retry |
| 2 | Medium | Refusal counts lived only in the view model, so each launch began with dead taps behind a page saying Android would ask | Fixed: `blocked` and the counts are kept in preferences; a precise grant clears them; host test for a restart |
| 3 | Low | The upgrade path ignored a visit to Settings, contrary to the KDoc | Fixed: it honours it; granting approximate from nothing clears the counts; host test |
| 4 | Low | A full phone or an unreadable release on a first launch left the card saying the map comes "when it is online" while online | Fixed: `NetStatus.unreadable` gives its own card ("Couldn't store the map": free space or update, then try again) |
| 5 | Low | The offline line's speech included the middle dot; the doc claimed three location states while the test covered two | Fixed: a spoken sentence without the dot; `FirstRunTest` covers Allow precise |

## Round 4 (diff to `8af6cd6`): 5 low findings, all accepted; all round-3 fixes confirmed

Round 4 was the last round allowed; it found no high or medium defects.

| # | Severity | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | Low-medium | The saved "blocked" state could go stale after a change outside Bushline's own Settings path (a revocation that restarts the process, Android's reset of unused apps) | Fixed: saved with the access it was judged at; on return to the app a different access clears it, as a visit to Settings does |
| 2 | Low | The no-map card was hidden whenever Welcome was anywhere in the stack, so a page opened over it left a blank map | Fixed: hidden only while Welcome is the page on screen |
| 3 | Low | "A notification lets you pause or end it" is untrue if notifications are refused | Fixed: "Pause or end it in Bushline, or from its notification if you allow notifications." |
| 4 | Low (doc) | The design doc's no-map list missed the "Couldn't store the map" card | Fixed |
| 5 | Nit | Two identical branches in `Refusals` | Fixed: folded, with the reason kept |

