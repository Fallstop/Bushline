# Elevation (W8) review ledger

The reviewer is Claude Opus 5.5 at high effort, a fresh delegate each round, and never edits. Scope is the `t3/elevation` diff against its merge base with `main`. Design and docs: [elevation-profiles.md](elevation-profiles.md).

## Round 1 (2026-11-04)

23 findings: 1 medium-high, 2 medium, the rest low or nit. The decision on each:

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| 1 | Medium-high | A cell join with a neighbour that has a lower maxzoom made one-pixel "no data" gaps, because the neighbour's 204 was read as authoritative. | **Fixed.** Each weighted pixel is judged by its own cell; a zoom the cell does not publish sends the sample coarser. The datum now also needs every corner's cell to be NZVD2016. Tests: `joinWithACoarserNeighbourFallsBackInsteadOfGapping`, `datumNeedsEveryCornerCellAndUnavailableFallbackIsDegraded`. |
| 2 | Medium | Following dropped the "approximate" label. | **Fixed.** The compact profile flags "Terrain at approximate position". |
| 3 | Medium-low | The national policy was silent on the fixture's 34 m no-data erosion. | **Fixed (docs).** The erosion is stated as specific to the fixture's reprojected grid and not applied; the positive-weight rule is kept exactly; no corridor claim is made. |
| 4 | Low | The coast claim was unverified. | **Verified.** The `nz9` RGB under every alpha-0 pixel is 0 m, (1, 134, 160). On the device the Kaikōura coast shows no dark band. Doc reworded. |
| 5 | Low | Credits and unverified sources sampled only every 8th point. | **Fixed.** Every sample is used. |
| 6 | Low | "No vertical datum stated" was said for any non-NZVD2016 value. | **Fixed.** A stated value is quoted ("states X, not NZVD2016"). |
| 7 | Low | On long lines the gap reason could be mislabelled. | **Fixed.** Separate point and interval "not on this phone" bits. |
| 8 | Low | The ≤1 pixel claim used the mean latitude. | **Fixed.** The pixel is taken at the line's highest latitude; the doc is softened about corners. |
| 9 | Low | Online failures read as "not on this phone", and coarse fallbacks were cached. | **Fixed.** Wording covers unreachable tiles; fallback profiles are marked degraded, noted, retryable and not cached. |
| 10 | Low | The cache key used a 32-bit hash. | **Fixed.** A hit is compared against the exact geometry. |
| 11 | Low | Prefetch couldn't be cancelled and used a new pool each time. | **Fixed.** Coroutine `async` on a shared IO pool limited to 6. |
| 12 | Low | Memory held for the process lifetime. | **Fixed.** Tile LRU cut to 16 (about 16 MiB); profile LRU sized by bytes (8 MB); both dropped on trim memory. `ShortArray` was not adopted: heights reach −10,000 to over 3,700 m at 0.1 m, more than 16 bits hold. |
| 13 | Low | Misleading text before the release loads. | **Fixed.** Separate loading, no-release, no-elevation and unsupported-encoding states. |
| 14 | Low | The chart dropped run ends. | **Fixed.** Runs keep their first and last samples. Test: `drawnRunsKeepTheirEndsAndJoinsReadTheNextPart`. |
| 15 | Nit | The marker and readout disagreed at a part join. | **Fixed.** Both use the next part's start. |
| 16 | Nit | "Climb left" started up to one sample behind you. | **Fixed.** Counting starts from the interpolated height at your position. |
| 17 | Nit | Accessibility. | **Fixed.** The chart exposes slider semantics (range plus set progress) for TalkBack; the source switch is 48 dp. |
| 18 | Nit | Scrubbing recomposed the whole section. | **Fixed.** The cursor is read only by the readout and the chart's drawing. The marker flow is a `StateFlow`, which already conflates. |
| 19 | Nit | "LINZ" hardcoded; relief credited when not drawable. | **Fixed.** Neutral text; the credit needs a MapLibre-drawable encoding. |
| 20 | Nit | Dead `ProfileChart(ElevationProfile)` adapter; duplicated hysteresis constant. | **Constant fixed.** **Adapter kept:** W7's unmerged LinePages restructure may still call it. Its `cursor` meant your position, so mapping it to `you` is correct; a comment says so. |
| 21 | Nit | Following an imported route used a different source kind. | **Fixed.** Following uses the route page's kinds. Mixed routes stay `DOCUMENTED_GEOMETRY`: the imported geometry dominates the claim. |
| 22 | Nit | Walk parts rebuilt on every recomposition. | **Fixed.** `remember(w.runs)`. |
| 23 | Nit | Over 50,000 parts would exceed the sample cap. | **Fixed.** Refused above `MAX_SAMPLES / 4` parts. |

Verification: `:shared:allTests` (JVM 135, Android host 130), `:androidApp:testDebugUnitTest` (159), `lintDebug` and `assembleDebug` all pass. On the device, the profile renders, scrubs and shows the new attribution.

## Round 2 (2026-11-04)

No high or medium findings. 22 of the 23 round-1 fixes held; #9 held only in part. There were 13 new findings, all low or nit. The decision on each:

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| 1 | Low-medium | A hole at a coarser zoom, after a finer tile could not be read, was called "no data" and cached (round-1 #9 incomplete). | **Fixed.** It reads as "couldn't be read" and marks the profile degraded, so it isn't cached and offers "Try again". The fall-through returns no data unless something was unavailable. Test: `aHoleFoundAfterAnUnreadableFinerTileIsNotCalledNoData`. |
| 2 | Low | The Chathams and antimeridian exclusion was not enforced. | **Fixed.** `NationalDemPolicy` has an explicit reviewed area (166–179° E, 34–47.6° S); a line with any point outside is refused. Test: `policyAreaAndPartCapRefuse`. |
| 3 | Low | A corrupt installed archive could crash a profile. | **Fixed.** Any exception except cancellation becomes "unavailable" (a gap). |
| 4 | Low | Credit and unverified-source text used a different cell set from the datum flag. | **Fixed.** The sampler records every cell whose pixels went into a height; datum text, credits and the unverified list all use it. No per-sample geometry work on the main thread. |
| 5 | Low | TalkBack said only a percentage; the totals row could clip. | **Fixed.** `stateDescription` is the readout ("3.2 km · 812 m"); totals use a wrapping `FlowRow`. |
| 6 | Low | The cross-check tool and its result predated round 1. | **Fixed.** The tool uses the highest latitude; re-run on 2026-11-04 it matches the app to the metre (2,992 samples, climb 3,360 m). The doc dates both results. |
| 7 | Nit | Highest and lowest included isolated heights. | **Fixed.** Taken over covered samples only. |
| 8 | Nit | The fall-through said "not on this phone" with nothing unavailable. | **Fixed** (with #1). |
| 9 | Nit | Two doc lines were out of date. | **Fixed.** |
| 10 | Nit | FollowPanel comment; a deleted route was recorded as DOC; import order. | **Fixed.** |
| 11 | Nit | Untested round-1 fixes. | **Mostly fixed.** Tests added for the interval offline bit, climb from an interpolated start, the part cap, the policy area and #1. The pixel-latitude change is covered by the matching cross-check. ProfileService's cache rules use Android's `LruCache` and `ComponentCallbacks2`; they are not unit-tested here. |
| 12 | Nit | The profile cache under-counted its memory. | **Fixed.** `sizeOf` includes the kept geometry. |
| 13 | Nit | An empty 200 counted as authoritative no-data. | **Fixed.** Treated as unavailable; 204 is the empty signal. |

Verification: `:shared:allTests` (JVM 139, Android host 134), `:androidApp:testDebugUnitTest` (159), `lintDebug` and `assembleDebug` pass. On the device, the offline 20.6 km profile was re-measured and cross-checked.

## Round 3 (2026-11-04)

No high or medium findings. All round-2 fixes held except #12, which round 2's #7 fix partly undid. There were 9 findings, all low or nit. The decision on each:

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| 1 | Low | A kept list of covered indices was not counted by the cache's `sizeOf`. | **Fixed.** Min/max are computed in one loop over a `covered(i)` test; nothing extra is kept. |
| 2 | Low | File heights' highest, lowest and readout came from a thinned series that could skip a summit. | **Fixed.** New `FileProfile` keeps every point for totals and the readout; the drawing thins by bucket min/max. Climb and descent come from the same parts. Test: `FileProfileTest`. |
| 3 | Nit | "Coarser grid" note shown when the coarser zoom gave only a hole. | **Fixed.** `degraded` is set only when a coarser height stood in. |
| 4 | Nit | `elevationAt` returned lone heights at exact sample distances. | **Fixed.** Exact samples answer only when covered. Test: `loneHeightsAreNotReportedAndNeighbourCellsAreRecorded`. |
| 5 | Nit | Sparse sampling ignored the datum of the checks inside an interval. | **Fixed.** New interval-unverified bit; such an interval is never counted NZVD2016. Test: `anUnverifiedStretchInsideASparseIntervalIsNotCountedVerified`. |
| 6 | Nit | "Terrain here" shown for an untrusted match. | **Fixed.** It reads "At last match". |
| 7 | Nit | TalkBack read a position before any touch. | **Fixed.** The hint is read until the mark is set. |
| 8 | Nit | Tiles prefetched for lines about to be refused. | **Fixed.** `DemProfiles.refusal` (policy date, source, part cap, length, policy area) runs before any fetch. |
| 9 | Nit | Round-2 #4 and #7 untested. | **Fixed.** Covered by the test for #4 above. |

Verification: `:shared:allTests` (JVM 141, Android host 136), `:androidApp:testDebugUnitTest` (161), `lintDebug` and `assembleDebug` pass. On the device the file-heights view renders with full-resolution totals.

## Round 4 (2026-11-04, final)

The branch was clean apart from one low test gap and three nits; no correctness, datum, accessibility or rule defects. All round-3 fixes held, and two were untested in practice (#1, #4). This was the fourth round, so the loop stops here, with these fixed directly:

| # | Severity | Finding | Decision |
| --- | --- | --- | --- |
| 1 | Low | The lone-height test never produced a lone height, so it checked nothing. | **Fixed.** It builds a `DemProfile` through its internal constructor with a lone 99 m height between gaps, and asserts that `elevationAt` refuses it and that min/max ignore it. |
| 2 | Nit | The doc's Following source kinds and the "At last match" wording were out of date. | **Fixed.** |
| 3 | Nit | `FileProfile` kept boxed heights and searched linearly. | **Fixed.** Min/max come from each part's profile, and `heightAt` binary-searches. |
| 4 | Nit | "Sampled" used the start latitude, not the sampler's. | **Fixed.** `DemProfile.pixelLatitude` is shared. |

Verification: `:shared:allTests` (JVM 141, Android host 136), `:androidApp:testDebugUnitTest` (161), `lintDebug` and `assembleDebug` pass.
