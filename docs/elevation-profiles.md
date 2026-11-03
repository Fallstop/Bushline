# Elevation: hillshade and profiles (W8)

Branch `t3/elevation`, started 2026-11-03 from `main` at `a9410eb`. The `elevation` release layer drives two things: relief shading on the map, and terrain profiles for routes, DOC tracks, walks and imported routes. The layer contract is in [tile-api.md](tile-api.md#elevation-bushlinedem). It is Mapbox Terrain-RGB as lossless WebP, z5–13, with alpha-0 no-data and a vertical datum per source.

Everything below was developed against `2026.11-nz9`, whose only elevation data is four sample z10 cells: Aoraki, the Ashburton plains, Doubtful Sound and the Kaikōura coast.

## Hillshade

**Proof on device.** MapLibre Native 13.7.1 decodes the lossless WebP tiles as `raster-dem` with `"encoding": "mapbox"`. Aoraki's relief draws correctly on `Bushline_Test` (Android 16 emulator).

A second, independent check: profiles decoded on the device match a Python decode of the same tiles (see [Measurements](#measurements-emulator)).

**The alpha-0 cliff, and the fix.** MapLibre ignores alpha in DEM tiles, so no-data reads as 0 m.
- A cell tile (z10–13) lies wholly inside or outside a cell, so it never mixes heights and no-data across a cell edge.
- An overview tile (z5–9) can mix them.
- Where a cell tile is empty (204), MapLibre falls back to the parent overview tile. That tile drew a false cliff from about 2,000 m down to 0 m: a dark band along the sample cell's edges, seen on the device.
- `ReliefStyle` splits the layer into two sources:
  - `dem` holds the cells, from the cell zoom (10) up;
  - `dem-overview` holds the overview, below the cell zoom.
- Each hillshade layer is duplicated, one per source, with matching min and max zooms. The band disappeared on the device.
- Coasts: every alpha-0 pixel in the `nz9` tiles stores the RGB of 0 m, (1, 134, 160). On the device, the Kaikōura coast shows no dark band, so MapLibre does not premultiply the colour away (which would read as −10,000 m). The small real step to sea level stays.
- Nationally, any gap between surveys inside a cell would still read as 0 m in MapLibre's shading. The steward's composite fills land from the 8 m base, so none is expected; re-check on `nz10`.

**Style, in the Kōkōwai identity.**
- Shadow is bark-brown ink `#2a211b`, highlight is the paper, and light comes from the north-west (315°, anchored to the viewport) as on a printed map.
- Exaggeration eases off with zoom.
- Relief sits over the basemap and under every line and label: streams, roads, tracks, routes, walks and the profile marker.

| Basemap | Relief | Why |
| --- | --- | --- |
| OSM | On by default. Shadow 0.5, highlight 0.32, exaggeration 0.55→0.3 | Alpine OSM is nearly blank without it. The first tuning (highlight 0.55) bleached sunlit forest into rock-like patches, so it was toned down. |
| Topo50 | On by default, lighter. Shadow 0.34, highlight 0.12, exaggeration 0.35→0.18 | Topo50 has contours but no shading. A little valley-side shade separates ridges where contours crowd on a phone, without dulling the sheet's own colours. |
| Aerial | Never drawn | The photos carry real sun shadows (from the north). Drawn relief doubled and contradicted them, greyed snow and left a seam where DEM coverage ended. |

**Layers page.** "Hillshade" sits under "On the map", with a line that says what it is ("Relief from the map's elevation data · N map cells"), or that aerial is left alone. The choice persists. Basemap previews follow it. The credit line under the map names the elevation licensors while relief is drawn.

**Offline areas.** Elevation is an optional chip in the area chooser, selected by default, with its exact size from the release index. For example, Aoraki's cell is 19.4 MB, which is 19.07 MB of cell archive plus the 295 KB overview. Installed elevation draws relief and serves profiles in airplane mode; this was checked on the device.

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
- Tiles on the route are prefetched six at a time (cancellable coroutines) into a 16-tile LRU of decoded heights, about 16 MiB.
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
- Touching or dragging the chart moves an ochre mark on the map and shows the distance and height under the finger.
- Following shows your matched distance as a fix-blue mark on the section's profile (grey when not trusted), with "Terrain here" ("At last match" when the match is not trusted), "Climb left" and "Descent left", flagged "Terrain at approximate position".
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

## Open issues

- **National re-verification** waits for `2026.11-nz10`. To check:
  - the overview's size, since every area downloads it;
  - coasts beyond Kaikōura;
  - relief across cell joins;
  - the datum split where LiDAR cells meet the base.
- **Elevation tiles re-download online** although the server marks them `immutable` for a year. The HTTP cache held only 696 KB after several profiles. This lives in the shared interceptor and cache (W2/W3).
- **Planning taps lag on the emulator.** After the first point, taps took seconds to land, and quick taps were lost, probably main-thread work in plan legs (W2). Unrelated to elevation, but it made test routes slow to draw.
- **Profile marker framing.** The scrub marker can sit off-screen when the map is panned away. W5's padded `MapCommand.Frame` is available if we want the map to follow it.
- **MapLibre's DEM border backfill** can show a faint seam at a tile edge while a neighbouring tile is still loading. It was seen once offline and cleared when the tile loaded.
