# Elevation profiles and hillshade

The [elevation layer](tile-api.md#elevation-bushlinedem) is a lossless WebP pyramid in Mapbox Terrain-RGB, with an opacity mask and a vertical datum per source. The current national checks use `2026.11-nz17`. The earlier emulator measurements below use `nz9` and its four sample cells.

## Hillshade

The same raw tile has two uses. The chart keeps a gap at every missing height. Shading needs an opaque sea-level pixel instead. Decoding a transparent pixel as premultiplied RGB zero would produce a −10,000 m cliff. For Mapbox Terrain-RGB, 0 m is RGB (1, 134, 160).

- In Bushline's [MapLibre Android build](../tooling/maplibre/README.md#terrain-shading), DEMData substitutes that colour in the existing row copy, before backfilling the one-pixel border. The HTTP cache and profile decoder keep the original mask.
- The stock SDK uses `DemFillInterceptor`. Its cache key uses `#fill`, distinct from `#mask` on the native path. The application strips both fragments before looking up the original tile.
- The browser's relief worker makes the same substitution. Its independent profile worker leaves gaps. Each worker reuses a scratch canvas with the copy operation, so water fully erases the preceding tile.
- Android's `ReliefStyle` separates the z5–9 overview from detailed cells at z10 and above. An unavailable cell cannot cause the renderer to stretch a parent overview across a survey edge.

**Map style**
- Shadow is bark-brown ink `#2a211b`, highlight is the paper, and light comes from the north-west (315°, anchored to the viewport) as on a printed map.
- Exaggeration eases off with zoom.
- Relief sits over the basemap and under every line and label: streams, roads, tracks, routes, walks and the profile marker.

| Basemap | Relief | Why |
| --- | --- | --- |
| OSM | On by default. Shadow 0.5, highlight 0.32, exaggeration 0.55→0.3 | Alpine OSM is nearly blank without it. The first tuning (highlight 0.55) bleached sunlit forest into rock-like patches, so it was toned down. |
| Vector Topo | No extra hillshade | LINZ already provides the cartography. |
| Aerial | Never drawn | The photos carry real sun shadows (from the north). Drawn relief doubled and contradicted them, greyed snow and left a seam where DEM coverage ended. |

**Layers page.** "Hillshade" sits under "On the map", with a line that says what it is ("Relief from the map's elevation data · N map cells"), or that aerial is left alone. The choice persists. Basemap previews follow it. The credit line under the map names the elevation licensors while relief is drawn.

**Offline areas** include optional elevation. Small selections keep individual tiles with a one-pixel margin for interpolation. Larger selections use the published archives. The 33,587,936-byte overview is unnecessary for the detailed profiles.

## Profiles

**Sampling** (shared, `elevation/DemTiles.kt` and `DemProfile.kt`):
- Each part of a line is resampled evenly, about one pixel of the finest zoom apart (6.7–6.9 m at z13 in the South Island). The pixel is taken at the line's highest latitude, where it is smallest.
- So a hole cannot sit unseen across a sample interval, except where the line only clips the corner of the hole's influence.
- A line over 100,000 samples is sampled more sparsely. Each interval is then still checked pixel by pixel before it counts as covered.

**Heights:**
- Bilinear between pixel centres.
- A height exists only when every pixel with positive weight is opaque. Alpha 0 means no data, and so does any partial alpha.
- Each weighted pixel is judged by its own cell. Where it falls in a cell that does not publish the zoom being tried (a cell may stop at a lower maxzoom), the sample goes to a coarser zoom rather than becoming a gap.
- A height is NZVD2016 only when every weighted pixel's cell is.
- No hole is filled, averaged across or nearest-filled.

**Zoom choice and tile sources:**
- Each sample uses the finest zoom whose tiles are available, z13 down to the cell zoom.
- An empty tile (204) is authoritative no-data, so no coarser zoom is tried.
- An unavailable tile (not installed, and offline or the request failed) falls back to coarser zooms. A profile that needed such a fallback is marked degraded, says so, offers "Try again" and is not cached.
- The overview is never used for profiles.
- Tiles come through the map's own OkHttp client, so the interceptor's rules apply: installed areas first, then the live server only when online.

**Gaps stay gaps.** Every interval records whether it is covered. A gap is reported with its reason: no data (sea, or beyond coverage), or not on this phone. Parts are never joined: a walk's recording gaps, a DOC track's separate parts and an imported route's parts each start a new run. The chart draws gaps hatched and part joins as dashed rules.

**Climb.**
- Ascent and descent count steps over 4 m (the existing `ElevationProfile.HYSTERESIS_M`), within covered stretches only. Partial profiles say "Climb and descent count the covered X only".
- The DEM is bare earth: a bridge reads as the gorge under it (see the Hooker Valley swing bridges).

**Speed and memory.** Profiles build on `Dispatchers.IO`, one at a time.
- Android prefetches up to 16 distinct tiles in route order, six in flight at once. It skips uncovered cells and never follows a break to the next part. A separate 64-entry cache keeps authoritative empty replies. Failed reads remain retryable.
- A 512² tile uses 512 KiB in the decoded cache. The unsigned 16-bit code stores the exact RGB integer less 80,000, with 65,535 reserved for missing. At the published interval that spans −2,000 m to 4,553.4 m. An outlier switches the tile to a full float grid without clipping. A 32-row scratch strip replaces the extra full ARGB copy. A standard 16-tile cache uses 8 MiB for samples.
- Across saved editions the reader chooses the index with most locally available tiles in the initial cacheful, favouring the active edition on ties. Only identical archive hashes permit numerical reuse across releases. A plain map tile may still fall back to an older area. The Android data disclosure names the terrain edition.
- Finished profiles are cached, up to 8 MB, by release, layer index hash, policy, coordinate source and geometry; a hit is compared against the exact geometry.
- A profile with unreadable stretches, or one that is degraded, is not cached, so it fills in once connected or downloaded; it also offers "Try again".
- Both caches are dropped when Android asks the app to trim memory.

**Where profiles appear:**

| Page | Line | Source kind |
| --- | --- | --- |
| Your route | Its parts (`RoutePlanner.parts`) | `MAP_SELECTION`; imported routes `DOCUMENTED_GEOMETRY` |
| DOC track | All its parts, unjoined | `DOC_OUT_SR_4326` |
| Your walk | Its runs, unjoined, titled "Terrain under your walk" | `GNSS` (horizontal only) |
| Following | The followed section | As its route or track page: `MAP_SELECTION`, `DOCUMENTED_GEOMETRY` (imported) or `DOC_OUT_SR_4326` |

**Display.**
- Totals: distance, climb, descent, highest and lowest.
- Scrubbing moves a dot and updates the distance and height. After a 180 ms pause an obscured dot comes back into view at the same zoom and bearing. The compact live-follow chart never moves the camera. A new map gesture or camera command cancels a pending move.
- Following shows your matched distance as a fix-blue mark on the section's profile (grey when not trusted), with "Terrain here" ("At last match" when the match is not trusted), "Climb left" and "Descent left" (what remains of the line's totals above, so never more than those), flagged "Terrain at approximate position".
- With TalkBack the chart acts as a slider: adjusting it moves the mark.

**Imported routes (W5) carry their own heights.** The terrain profile is primary. "File heights" is a switch, never a blend:
- File heights are drawn and totalled alone, part by part, and labelled "Heights from the file · datum unknown".
- A note explains they are often a phone's GNSS height above the ellipsoid, which can be tens of metres from sea-level heights.

## Datum honesty

- **Datum per cell.** The pixels do not record their source, but the cell index does: `cells[].sourceIds`.
  - A sample is NZVD2016 only when every source of every cell its weighted pixels fall in has `verticalDatum: "NZVD2016"`.
  - Where the cell includes the 8 m base (`verticalDatum: "unverified"`), the sample is unverified.
  - An interval is verified only when both ends are.
- **The label says which.** "Heights NZVD2016", "Height datum unverified", or "NZVD2016 for X · datum unverified for Y".
  - The unverified source is named from its metadata ("New Zealand Contour-Interpolated 8m DEM: no vertical datum stated").
  - Each profile credits its sources with their own attribution text.
- **Aoraki shows both cases.** Its cell is LiDAR only (NZVD2016). The Doubtful Sound cell includes the 8 m base (unverified).
- **Horizontal alignment** follows [native-datum-policy.md](native-datum-policy.md): route, track and GNSS positions (WGS84 by declaration) are used as NZGD2000 query positions with no shift. The policy is `NationalDemPolicy` (`nz-dem-hiking-approx-v1`), the reviewed extension of the Anchorage policy:
  - the reviewed area is 166–179° E, 34–47.6° S: the mainland, Stewart Island and near-shore islands. A line with any point outside it is refused, so a Chathams cell published later gets no profile until it has its own review. Within the area, heights exist only where the release publishes cells;
  - it uses the same 2040-01-01 horizon;
  - unknown coordinate sources are refused.
  - The Anchorage fixture's 34 m no-data erosion is not applied. It was a margin for that fixture's own reprojected 501² grid. The national tiles are the steward's published grid, with no-data marked per pixel. Profiles keep the positive-weight rule exactly and claim nothing about a corridor around the line: a height at the edge of a hole is a valid sample of that grid, not a guarantee that the ground beside it is surveyed.
  - Every profile carries a `DemAlignment` record (operation `IDENTITY_DISPLAY_ASSUMPTION`, policy id and version, release and index hash). The page says "Approximate: map positions are taken as NZGD2000 with no datum shift".
- **GNSS heights are never relabelled.** Following still shows "GNSS height … above the WGS84 ellipsoid, not sea level" separately from "Terrain here".

## National terrain checks

On 12 December 2026 UTC, release `2026.11-nz17` contained 459 z10 cells. Of those, 234 listed only NZVD2016 sources. The other 225 carried at least one unverified source. The checks below sample nine z13 tiles, totalling 1,277,330 bytes of WebP. These are representative local tests. They do not verify the accuracy of the underlying survey.

- Pillow independently decoded the alpha and RGB of 2,359,296 pixels. The Android profile float grid and legacy sea-level mask matched their SHA-256 hashes on a OnePlus 6T and a 64-bit Android 16 emulator. All 2,531 fractional samples matched the expected statuses and heights within 0.1 mm. They include shorelines near Abel Tasman, Wellington and Rakiura, Aoraki, Doubtful Sound and two mixed-datum cell joins. Each join has 14 verified and 19 unverified probes. The composite profile retained three gaps, 12,156.63 m covered and 7,671.45 m verified.
- Every Vulkan image in six 384 × 384 views matched the legacy lossless fill on its own device. An opaque black sea in the Abel Tasman control changed the image. Across four Java/native/native/Java passes on the OnePlus, the sum of six per-view median snapshot times was **1,577 → 1,137 ms**. This includes snapshot setup and GPU work. Tracked Java allocations fell from 15.16 MB to 3.60 MB. These figures do not measure frame rate or total GPU memory.
- Chromium with SwiftShader and ANGLE Vulkan matched all 2,359,296 shaded-input pixels. The production web worker reproduced the 2,531 sample statuses, with worst float32 error 0.1221 mm. Cache Storage replay requested zero additional tiles. The browser uses the finest grid, reports unverified coverage explicitly, and keeps missing posts as gaps.
- The physical phone ran Android 13, R8, ART speed compilation, thermal status 0 before and after each process. Each build had six process runs, one warm-up per stage and nine measured iterations per run. The two implementations saw identical local bytes and produced identical checksums. ART allocation counters exclude native bitmap storage. The baseline used full float grids and a full ARGB copy.

| Operation | Median before | Median after | Java bytes before | Java bytes after |
| --- | ---: | ---: | ---: | ---: |
| Decode nine tiles | 86.595 ms | 73.324 ms | 21,053,440 | 7,487,488 |
| Sample 25,310 positions | 45.761 ms | 21.781 ms | 12,255,232 | 1,097,728 |
| Build a 2,642-point profile | 6.418 ms | 3.380 ms | 1,671,168 | 491,520 |

To repeat, supply the tile store with `current.json`, release metadata and the original objects. The fixture belongs only in the test APK. Build the native dependencies as in the [root instructions](../README.md#build-and-run).

```sh
tooling/maps/.venv/bin/python tooling/maps/dem_fixture.py "$HOME/.local/share/bushline/tiles" build/terrain-fixture
./gradlew -Pbushline.testAssets=build/terrain-fixture -Pbushline.testBuildType=benchmark \
  :androidApp:assembleBenchmark :androidApp:assembleBenchmarkAndroidTest
adb install -r androidApp/build/outputs/apk/benchmark/androidApp-benchmark.apk
adb install -r androidApp/build/outputs/apk/androidTest/benchmark/androidApp-benchmark-androidTest.apk
for app in nz.bushline.app.bench nz.bushline.app.bench.test; do adb shell cmd package compile -m speed -f "$app"; done
adb shell am instrument -w -e bushlineTerrainPerformance true -e bushlineReliefPerformance true \
  -e class nz.bushline.app.TerrainPerformanceTest,nz.bushline.app.ReliefPerformanceTest \
  nz.bushline.app.bench.test/nz.bushline.app.BushlineTestRunner
adb logcat -d -s BushlineDEM:I BushlineRelief:I
(cd web && pnpm build && pnpm test:terrain)
```

Set `ANDROID_SERIAL` when several devices are attached. The browser check accepts `CHROME_BIN` and `BUSHLINE_VULKAN=1`.

## Measurements (emulator)

All on `Bushline_Test` (Android 16 x86_64 emulator, software GL, debug build) on 2026-11-03. These are emulator numbers, useful only to compare builds on this setup.

**Profile sampling, end to end** (prefetch plus sampling, from `ProfileService` log lines, a fresh process each run):

| Case | Runs | Total |
| --- | --- | --- |
| 20.6 km route, Aoraki, installed area, airplane mode (2,989 samples), 2026-11-03 build | 3 | 310, 142, 196 ms (prefetch 79–159, sampling 54–151) |
| Same route after review round 2 (2,992 samples), 2026-11-04 | 3 | 358, 288, 157 ms (prefetch 44–209, sampling 113–149) |
| 22.1 km route, Ashburton, live (3,218 samples), HTTP cache cleared | 4 | 674, 478, 936, 591 ms (prefetch 309–794, sampling 45–169) |
| Same, HTTP cache kept | 2 | 773, 575 ms: no faster (see open issues) |

Correctness check: `tooling/elevation/profile_check.py` decodes the same z13 tiles independently, with PIL's WebP decoder and the same sampling.
- 2026-11-04, after review round 2: for the 20.6 km route it gave 2,992 samples, min 1,092 m, max 2,942 m, climb 3,360 m and descent 4,459 m. The app's page showed the same to the metre.
- 2026-11-03, before the round-1 pixel-latitude change: both gave 2,989 samples, climb 3,342 m.

**Hillshade frame cost** (MapLibre `RenderingStats` per frame via the debug-only `FrameStats`, `tooling/elevation/frame_session.sh`):
- Method: Aoraki z12, a warm-up of two rounds of four pans, then three measured rounds. Runs alternated on and off, two repetitions each.

| Basemap | Relief | Frames | Encode p50 / p90 / p99 | Render p50 / p99 | Draw calls p50 | PSS |
| --- | --- | ---: | --- | --- | ---: | --- |
| OSM | off | 511, 574 | 20.1 / 32.4 / 51.5; 19.4 / 30.6 / 54.7 ms | 0.46 / 10.8; 0.40 / 9.7 ms | 99, 84 | 268, 270 MB |
| OSM | on | 443, 497 | 25.8 / 39.9 / 55.0; 21.8 / 33.5 / 45.4 ms | 0.48 / 12.6; 0.39 / 3.9 ms | 103, 103 | 250, 274 MB |
| Topo50 | off | 494, 547 | 23.0 / 34.9 / 63.1; 21.6 / 30.5 / 40.9 ms | 0.51 / 20.0; 0.45 / 14.6 ms | 105, 105 | 265, 277 MB |
| Topo50 | on | 484, 483 | 25.1 / 35.8 / 48.3; 25.4 / 37.0 / 47.7 ms | 0.40 / 4.2; 0.40 / 3.3 ms | 109, 109 | 269, 259 MB |

- Relief adds about 2–6 ms of CPU encode per frame at the median on the emulator, and about 4 draw calls.
- Over the same session, about 10% fewer frames were drawn.
- No PSS change shows above the ±15 MB run-to-run noise.
- Phone numbers are not measured here; the Pixel belongs to W6.

## Edits to other workstreams' files

All small and additive:
- `map/AlidadeStyle.kt`: relief visibility rules.
- `map/MapHost.kt`: profile marker hook; debug `FrameStats`.
- `map/MapCredits.kt`: `drawn()`, plus a `relief` flag for `line` and `credits`.
- `map/Previews.kt`: a `relief` parameter.
- `tileapi/LayerSources.kt`: the `dem` source and the `ReliefStyle.split` call.
- `tileapi/TileRuntime.kt`: `http` getter.
- `assets/style/alidade.json`: two hillshade layers.
- `shell/ShellState.kt`: `Overlays.hillshade`.
- `shell/ShellViewModel.kt`: persists it.
- `shell/ShellLayout.kt`: credit line flag.
- `panels/LayersPage.kt`: toggle row; preview flag.
- `panels/AreaRows.kt` and `panels/NewAreaPage.kt` (W3): the Elevation chip and facts.
- `panels/LinePages.kt` (W7): sections on the track and walk pages.
- `panels/ImportParts.kt` (W5): `RouteElevation` delegates to the terrain section.
- `panels/FollowPanel.kt`: section profile.
- `panels/CreditsPanel.kt`: relief flag.
- `panels/ProfileChart.kt`: the old signature is kept as an adapter.
- `AppGraph.kt`: `profiles`.

## Remaining checks

- Resource use during a long recording with repeated profile reads still needs a field trial.
- MapLibre can briefly show a seam during progressive border backfill. The pixel tests compare settled renders.
- Elevations above the ellipsoid and the terrain's height datum remain distinct. A device check cannot validate survey accuracy.
