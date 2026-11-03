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
