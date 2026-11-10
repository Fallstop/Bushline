# National coverage progress

Measured numbers only, with dates. Method: [coverage-pipeline.md](coverage-pipeline.md). Estimates are labelled as such.

## Current state (2026-11-10, `2026.11-nz15`)

| Layer | Published | Coverage | Notes |
| --- | --- | --- | --- |
| `osm` | `2026.11-nz15` | NZ mainland + Stewart Island, z0–14 | Protomaps 20261031 (Chathams excluded until antimeridian support) |
| `topo50` | `2026.11-nz15` | **National: 547 z10 cells (z8–13), 445 sheets, 2.9 GB** | AVIF q75 4:2:0 (`topo50-2`); Android device gate passes |
| `aerial` | `2026.11-nz15` | **6,109 cells, all of tiers 1 to 3 plus Kahurangi 2004–05: 99.0% of NZ's land** (271,211 of 273,927 km²; see the `nz15` entry) | 315.7 GB, 128 sources. The gaps fall back to the 10 m satellite layer |
| `elevation` | `2026.11-nz15` | **National: 459 z10 cells (z5–13), 84 sources, 4.37 GB** | Terrain-RGB lossless WebP (`dem-1`); LiDAR at 4 m over the 8 m base; the app fills no data for MapLibre (finding #29) |
| dataset `doc` | `2026.11-nz15` | National DOC tracks 3,257, huts 953, campsites 327 | W1's snapshot `doc-2026-11-03`, since `nz8` |
| dataset `places` | `2026.11-nz15` | NZ Gazetteer: 45,646 features (18,666 with an official name), about 1.07 MB gzip | Snapshot `gazetteer-2026-11-04`, rules reviewed over nine rounds (#30–#46); schema in [gazetteer.md](gazetteer.md) |
| `satellite` | `2026.11-nz15` | **All 58 z8 cells of the 2025–2026 10 m mosaic** (z0–12) | Rebuilt under `raster-2`; overview 822 KB |

`2026.11-nz3` was published 2026-11-01 09:41:54Z, retaining `nz2`.

`2026.11-nz4` was published 2026-11-01 11:02:31Z (00:02 NZDT on 2 November), retaining `nz3`. It contains every cell rebuilt under `raster-2`, the full-support alpha fix from review finding #16. Before the live publish it was assembled into a scratch store. `ReleaseStoreTest` (the app's parsers) verified 4 layers and 1,909 objects, first in the scratch store and then in the live store. Satellite and aerial tiles were fetched with HTTP 200, locally and through the tunnel.

`2026.11-nz5` was published 2026-11-01 17:37:38Z (06:37 NZDT on 2 November), retaining `nz4`. It adds 274 tier-1 cells (national parks and Great Walks so far: Canterbury, West Coast, Marlborough, Wellington, Otago and Tasman). It was assembled into a scratch store on `/home` and cross-checked (2,181 objects), then published live and re-verified (2,183 objects; the worker finished two more cells in between). Tier-1 tiles and archives were fetched with HTTP 200, locally and through the tunnel.

`2026.11-nz6` was published 2026-11-02 06:06:57Z (19:06 NZDT), retaining `nz5`. Tier 1 is complete: all 1,090 tier-1 cells plus the 4 measurement-only cells, from 67 surveys. The aerial layer JSON is 65,163 bytes (limit 256 KiB). It was assembled into a scratch store (2 min 22 s) and cross-checked (2,995 objects), then published live and re-verified (2,995). A Tongariro z16 tile was fetched with HTTP 200, locally and through the tunnel. The store is 49 GB; `/home` has 936 GB free.

For `nz4`: compared with `nz3`, 5 of 8 aerial cells and 48 of 58 satellite cells changed (cells with survey or coast edges), and 0 of 1,836 OSM cells. Phones re-download only the changed cells. The store is 1.9 GB. After `nz2` was dropped, `bushline-tiles gc --delete` removed 4 objects (8,491,249 bytes) used only by `nz2`, its fixture archives. The live store was re-verified afterwards (1,909 objects).

## Satellite base (`satellite-nz`, 2026-11-01)

- 508 source COGs, 6.80 GB, downloaded between 09:11:30Z and 09:34:29Z: **about 4.9 MB/s** with 48 streams.
- 58 cells, 545.4 MB, 7.0 min of cell wall time, no failures.
- The overview (z0–7) is box-averaged from the saved z8 composites.
- Attribution was verified on 2026-11-02 against LINZ's layer 125334 metadata, LINZ's imagery attribution guidance and the Copernicus Sentinel legal notice. Copyright is Planet's alone. LINZ is credited as the source, not as an owner. The mosaic is ESA Sentinel-2A/2B, so "Contains modified Copernicus Sentinel data 2025–2026" is kept, because the notice says it *shall* accompany adapted data. ESA is not a copyright holder. LINZ's layer description has a copy-paste date error ("September 2023 - April 2024"); STAC and the layer's opening sentence both say 1 September 2025 to 30 April 2026.

## Download throughput (S3 `nz-imagery`, ap-southeast-2, IPv4)

| When (NZDT) | Streams | Aggregate | Reference (Cloudflare-fronted Protomaps) |
| --- | ---: | ---: | ---: |
| 2026-11-01 19:55 | 1 | 1.49 MB/s (30 s) | — |
| 2026-11-01 19:55 | 16 (one object) | 2.72 MB/s | — |
| 2026-11-01 20:00 | 12 (8 IPs) | 3.85 MB/s | 4.3 MB/s |
| 2026-11-01 20:09 | 16 (4 objects) | 4.89 MB/s | 0.13 MB/s (one sample) |
| 2026-11-01 20:17 | 16 | 2.18 MB/s; 1 stream 0.07 MB/s | 33.1 MB/s |
| 2026-11-01 20:41 | 16 / 48 (48 objects) | 2.82 / 7.05 MB/s | — |

The interface received about 0.32 MB/s from other traffic during the 20:41 test, so the link was not saturated. Cloudflare reached 33 MB/s at 20:17. The per-connection limit on the Sydney route is therefore the constraint, and throughput scales roughly with connection count, so the pipeline uses 48 parallel 8 MiB ranges. An hourly sampler (`bushline-throughput.timer`, about 70 MB/hour) appends to `STATE/throughput.tsv` to find better hours.

At 3–7 MB/s, the estimated ~9.2 TB of source reads would take 15–35 days of continuous download. This is an estimate pending measured hidden-survey pruning.

## Lock `aerial-2026.11`

- `linz/basemaps-config` commit `581b44a87dfbd946ced1027c610b586ffa71c838`.
- 130 surveys pinned. 7 basemaps layers have no RGB EPSG:2193 collection in `nz-imagery` (Chatham, Auckland, Antipodes, Bounty, Campbell, Kermadec and Snares islands satellite imagery). Three were matched by alias: Waitaki 0.3 m, Mackenzie 0.3 m and nearshore islands 0.5 m.
- Planning first fetched about 3,400 item JSONs at roughly 4 items/s. Item footprints now come from LINZ sheet codes instead, so item JSON is fetched only for items that survive the spatial filter. The grid was fitted on 1,044 STAC footprints and matches all 54 Abel Tasman COG bounds exactly.

## Measurement region `tasman-measure`

Eight z12 cells, two each of forest/coast, farmland, alpine and urban, completed 2026-11-01 between 19:48 and 22:11 NZDT. Graded AVIF (z18 q35, z17 q50, z16 q65, z12–z15 q80), AOM speed 8, 4:2:0, lossless alpha, 512 px Web Mercator. Valid area is the z12 alpha-valid area; it includes captured sea where a survey covers water.

| Cell | Terrain | Surveys that drew pixels | Max zoom | Tiles | Bytes | Valid km² | MB/km² | Wall s | Block CPU s |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 4011/2568 Mount Owen | alpine | Tasman 2020 0.3 m | 17 | 1,365 | 39,701,992 | 53.63 | 0.74 | 31.1 | 220.9 |
| 4013/2563 Mount Arthur | alpine | Tasman 2024–25 0.25 m | 18 | 5,461 | 65,466,978 | 54.17 | 1.21 | 77.9 | 581.4 |
| 4016/2561 Riwaka/Motueka | farmland | Tasman 2023 0.1 m; 2024–25 0.25 m | 18 | 5,461 | 56,754,389 | 54.39 | 1.04 | 127.2 | 952.7 |
| 4017/2565 Waimea plains | farmland | Tasman 2023 0.075 m and 0.1 m; 2024–25 0.25 m | 18 | 5,461 | 55,615,337 | 53.95 | 1.03 | 89.3 | 647.3 |
| 4016/2559 Bark Bay | forest-coast | Tasman 2024–25 0.25 m | 18 | 5,461 | 54,420,487 | 54.61 | 1.00 | 99.3 | 732.3 |
| 4017/2559 Anchorage | forest-coast | Tasman 2024–25 0.25 m | 18 | 1,891 | 8,196,666 | 17.92 | 0.46 | 22.9 | 146.5 |
| 4019/2564 Nelson city | urban | Nelson 2025 0.075 m; Tasman 2024–25 0.25 m; Nelson 2018–19 0.3 m | 18 | 5,426 | 86,472,737 | 54.06 | 1.60 | 149.8 | 1,129.0 |
| 4018/2565 Richmond | urban | Nelson 2025 0.075 m; Tasman 2023 0.075 m; 2024–25 0.25 m | 18 | 5,461 | 87,356,558 | 53.95 | 1.62 | 153.0 | 1,129.2 |

Total **454.0 MB for 396.7 km² = 1.14 MB/km²**. Rebuilding 4016/2559 reproduced its archive byte for byte. Wall time is with 8 block workers under `nice 19`. Block CPU is the sum of block-job elapsed seconds, not measured CPU time.

Bytes per km² of that zoom's valid area, by terrain:

| Terrain | km² | MB/km² | z12 | z13 | z14 | z15 | z16 | z17 | z18 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| alpine | 107.8 | 0.98 | 1.2 KB | 5.3 KB | 23.1 KB | 94.2 KB | 236.9 KB | 358.7 KB | 509.5 KB |
| farmland | 108.3 | 1.04 | 1.2 KB | 4.7 KB | 17.5 KB | 68.6 KB | 169.3 KB | 298.1 KB | 477.5 KB |
| forest-coast | 72.5 | 0.86 | 0.9 KB | 4.2 KB | 19.1 KB | 72.5 KB | 172.6 KB | 256.8 KB | 336.6 KB |
| urban | 108.0 | 1.61 | 1.4 KB | 6.1 KB | 24.5 KB | 96.6 KB | 254.1 KB | 482.8 KB | 748.0 KB |

z18 is 35–46% of a cell's bytes; z17 is 26–33%. The alpine z18 figure comes from Mount Arthur only, because Mount Owen's 0.3 m survey stops at z17.

Sources: 16.83 GB downloaded, about 42 MB of source per valid km². This includes about 1.8 GB downloaded twice for Richmond, after a fixed bug evicted a failed cell's sources. It excludes the 20 Abel Tasman COGs read from the local seed copy.

| Survey and read level | Files | Bytes |
| --- | ---: | ---: |
| Tasman 2024–25 0.25 m, native, whole COGs | 65 | 9.143 GB |
| Nelson 2018–19 0.3 m, native | 23 | 2.789 GB |
| Tasman 2020 0.3 m, native | 12 | 1.507 GB |
| Nelson 2025 0.075 m, overview 0 (sparse) | 262 | 1.426 GB |
| Tasman 2023 0.075 m, overview 0 (sparse) | 209 | 1.250 GB |
| Tasman 2023 0.1 m, overview 0 (sparse) | 127 | 0.427 GB |
| Tasman 2004–05 1 m, native | 4 | 0.274 GB |

Sparse overview reads cost 1.1–5.4 MB per 0.075–0.1 m item, against tens of MB for whole files. Nelson 2018–19 0.3 m contributed pixels only to Nelson city and cost 2.8 GB. The 20 m pruning margin is conservative around urban edges; tightening it is a candidate saving, but should be measured first.

Download throughput rose overnight. The worker's 30 s samples averaged about 12 MB/s around 23:20 NZDT, and its status showed 28 MB/s at 00:02 NZDT (48 range streams), against 3–5 MB/s in the early evening. Measurement-region figures: 99 samples at 30 s intervals, median 3.65 MB/s, mean 4.10 MB/s, p90 6.46 MB/s, with 48 range streams.

### Estimates from this sample (not measurements)

- **Aerial output:** about 0.75–1.05 MB/km² for rural and alpine land. 0.3 m surveys have no z18, and Mount Owen was 0.74. Urban is about 1.6 MB/km² but under 1% of land. Over roughly 268,000 km² that is **about 200–280 GB**, plus captured sea.
- **Source download:** at ~40 MB/km² that is about 10.7 TB. At the measured 4.1 MB/s mean this is **about 30 days** of continuous download. This is the critical path.
- **CPU:** about 1.9 s of wall time per km² with 8 workers, or about 6 days nationally. It overlaps with downloading.

## Tier 1 plan (`aerial-tier1`, 2026-11-01)

1,090 z12 cells: national parks plus 2 km around DOC "Great walk/easy tramping track" tracks, ordered by Hilbert index. The most-used surveys are Southland 2005–2011 0.75 m (much of Fiordland, z16 maximum), West Coast 2024–2026 0.2 m and Otago 2017–2019 0.3 m. Replanning with corrected hidden-survey pruning (review finding #19) cut survey uses from 2,033 to 1,537 and unique source items from 15,937 to 13,387.

### Tier 1 first measurements (2026-11-02, 00:02–00:33 NZDT)

- 13 cells in 31 minutes, all 5,461-tile cells except at coasts, of 44–98 MB each (about 75 MB typical). Cell wall time was 99–162 s with 8 block workers.
- Downloads averaged 23.8 MB/s (13 samples) and kept ahead of the builder. Overnight, **CPU is the bottleneck** at the 8-thread workstation cap, not the network.
- Estimate (not a measurement): at about 2.2 min per cell, the remaining ~1,070 tier-1 cells take about **40 hours** and produce about **75 GB**.

### Tier 1 overnight (2026-11-02, 00:02–06:35 NZDT)

- 272 cells in 6.5 hours, **about 1.45 min per cell** (CPU-bound at 8 threads). No failures.
- Published aerial cells average **1.3 MB/km²** (282 cells, 14,237 km², 18.6 GB). That is higher than the measurement region (1.14), because national-park terrain is detailed and mostly 0.2–0.25 m imagery reaching z18.
- Estimates (not measurements): the remaining ~810 tier-1 cells take about **20 hours** at this pace. At 1.3 MB/km², all of NZ would be about **350 GB** if this terrain mix held. Lowland 0.3 m regions, which stop at z17, should come in lower.


## Incidents

- **2026-11-02, about 10:28–11:12 NZDT: worker stalled about 45 minutes** at tier-1 cell 3961/2653. One block-worker child was blocked in `futex_do_wait` (no OOM). The block pool was fork-started from the threaded worker process (download pool, heartbeat), and forking with threads can copy a held lock into a child that then deadlocks. **Fixed:** block workers now start with `forkserver`, and a watchdog (`BUSHLINE_BLOCK_TIMEOUT_S`, default 1,800 s) kills the pool and fails the cell for retry if a block hangs. `pmtiles_out` is loaded by file path instead of putting `tooling/native-imagery` on `sys.path`, because its `render.py` would shadow ours in forkserver children. The golden render test confirms byte-identical output. The stalled cell completed immediately after the restart.

## Tier 1 complete (2026-11-02, 00:02–19:03 NZDT)

- 1,090 cells in about 19 hours (including a 45-minute stall, see Incidents). There were **0 cell failures after the forkserver fix**, and 0 empty cells.
- Aerial totals (tier 1 plus the measurement region): 1,094 cells, 52,638 km² valid, 51.2 GB, **0.97 MB/km²**. Cells by maximum zoom: z16 325 (mostly Fiordland at 0.75 m), z17 242 (0.3–0.5 m), z18 527 (0.25 m or finer).
- Pace varied from about 1.5 min per cell for 0.2–0.25 m alpine cells to about 0.25 min for z16 Fiordland cells. The overnight download (10–32 MB/s) stayed ahead of the 8-thread builder.
- Estimate (not a measurement): at about 1 MB/km², all of NZ's land is roughly **260–350 GB** of aerial cells.

## National Topo50 (2026-11-03, 00:43–01:45 NZDT)

- Lock `topo50-2026-11-02`: 445 sheets from LINZ's map-chooser index (the 6 Chatham Islands sheets are excluded). Editions were confirmed by HEAD probes; 64.39 GB of GeoTIFFs were downloaded once into `~/.local/share/bushline/sources/topo50/`.
- Build: **547 z10 cells, 39,013 tiles, 4.18 GB, 46.4 min of cell wall time, 0 failures.** The cells cover 373,612 km² of opaque area at z10, sea inside sheets included, at **11.2 KB/km²**.
- **Not published.** A device check on the Android 16 emulator (branch `test/topo50-avif-444`, `90ca522`) showed the platform AV1 decoder (`c2.android.av1-dav1d`) outputs only 4:2:0. 4:4:4 tiles therefore decode with 4:2:0 colour shifts: RMSE 17.5 and 11.8 against 3.6 and 3.3 on the desktop, and 14 of 16 thin-feature probes are out of tolerance. MapLibre renders exactly the decoded colours. A physical device is not yet tested.
- Options are with the user: lossless WebP (estimated about 9 GB from the comparison's 2.2× ratio), AVIF 4:2:0, keeping 4:4:4, or decoding AVIF in the app.

## `2026.11-nz7` (2026-11-02 18:35:20Z, 07:35 NZDT on 3 November)

- **National Topo50 published**, replacing the Anchorage PNG fixture.
  - Rebuilt at q75 4:2:0 (`topo50-2`) in about 70 minutes from local sheets.
  - 547 cells, 2.90 GB, 7.8 KB/km² of opaque area (the 4:4:4 build was 4.18 GB).
  - The Android gate (`Topo50AvifTest`, Bushline_DevServer) passes. Android's platform decode is a faithful 4:2:0 decode with nearest-neighbour chroma, and is as close to the lossless reference as the desktop decode (see docs/topo50-codec.md).
- Aerial now has 1,284 cells (tier 1 plus the first 190 tier-2 cells), from 78 surveys.
- Verification:
  - The trial store's cross-check verified 3,728 objects; the live store was re-verified with 3,728.
  - An Aoraki z13 Topo50 tile was served as 136,267 bytes of AVIF, locally and through the tunnel.
  - `nz6` is retained, and the store is 61 GB.

## `2026.11-nz8` (2026-11-03 07:12:28Z, 20:12 NZDT)

- **First release with a dataset:** W1's national DOC snapshot `doc-2026-11-03` (tracks 3,257, huts 953, campsites 327; three gzip GeoJSON objects, the largest 1,405,591 bytes). The config was built in the main checkout from the committed lock.
- **Server first:** the dev server's `tiles` image was rebuilt from `main` at `eb801c9`, with the dataset routes. The previous image is tagged `bushline-tiles:pre-datasets-cd7d2410` for rollback. It served `nz7` unchanged before the publish.
- Aerial: 1,671 cells from 81 surveys, tier 1 plus the first 577 tier-2 cells. Topo50 and satellite are unchanged.
- **Trial:** published into a reflink copy of the live store, then:
  - `ReleaseStoreTest` verified 4 layers, 4,110 objects and 1 dataset (`doc 2026-11-03: tracks 3257, huts 953, campsites 327`);
  - against that store served on a loopback port, `DatasetCompatibilityTest` (3), `DatasetStoreTest` (6) and `DocRepositoryTest` (5) all ran and passed.
- **Live:** the same checks passed: 4,115 objects and 1 dataset verified, and the 14 dataset tests ran with none skipped.
- **Over HTTP**, locally and through the tunnel:
  - the descriptor and the tracks object returned 200 with strong `sha256-` ETags and no `Content-Encoding`;
  - the tunnel bytes hash to the object's SHA-256.
- `nz7` is retained (200), and the store is 87 GB.

## Elevation measurement (`elevation-measure`, 2026-11-03) and `2026.11-nz9`

These are four z10 cells (zooms 10–13), built from the `elevation-2026-11-03` lock (90 sources: 89 LiDAR 1 m DEMs read at their 4 m overview, plus the 8 m contour DEM as the base). Tier 2 paused for about 4 minutes, from 07:51Z to 07:55Z.

| Cell | Terrain | Tiles | Bytes | Valid z13 km² | KB/km² | Wall (8 workers) | Block CPU sum |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 995/650 | Alpine (Aoraki) | 85 | 19.07 MB | 800 | 23.8 | 4.8 s | 26.3 s |
| 987/657 | Fiord (Southland LiDAR + 8 m base) | 85 | 14.78 MB | 716 | 20.6 | 3.2 s | 15.6 s |
| 1000/651 | Plains (Ashburton) | 83 | 4.79 MB | 735 | 6.5 | 3.4 s | 17.4 s |
| 1006/645 | Coast (Kaikōura, mostly sea) | 15 | 0.66 MB | 65 | 10.2 | 2.2 s | 6.6 s |

- **Mean tile size by zoom** (z10 / z11 / z12 / z13):
  - alpine 317 / 294 / 259 / 210 KB;
  - fiord 308 / 273 / 221 / 154 KB;
  - plains 82 / 71 / 62 / 56 KB.
- **Lossless WebP** (quality 80, method 4) took 6–13 s of encode time per full cell, most of the block time.
- **Sources:** 133 objects, 1.80 GB. That is 1.44 GB of LiDAR 4 m overviews (117 items, about 12.3 MB each, half the whole-file mean) and 0.36 GB of whole 8 m tiles. The LiDAR overview compresses much worse than full resolution, so source bytes are about 5× my pre-measurement guess.
- **Overview** (z5–9) of the four cells: 295 KB.
- **National estimate (459 z10 cells, 432 touching LiDAR):**
  - output about 4 GB (range 1.6–6.4 GB at the plains-to-alpine rates over 268,000 km²);
  - sources about 90–150 GB, with items shared between neighbouring cells counted once;
  - CPU about 30–40 minutes. Downloads dominate: about 2–4 hours at 8–15 MB/s.
- **`2026.11-nz9`** (published 08:05:49Z, retaining `nz8`) carries these four cells as layer `elevation`, with `bushline.dem` = Mapbox Terrain-RGB (baseShift −10000, interval 0.1, nodata alpha 0).
  - The trial store passed `ReleaseStoreTest` (5 layers, 4,134 objects, 1 dataset) and the legacy-client `DatasetCompatibilityTest`. The live store passed the same checks.
  - An Aoraki z13 tile (7967/5200, 244,892 bytes, `image/webp`) is byte-identical locally and through the tunnel. Its heights run from 1,836.9 to 3,715.5 m with no gaps.
- **Datum:** 7 LiDAR sources record NZVD2016 under `verticalDatumScope: national-layer`; LINZ states it for the national LiDAR 1 m DEM, not per survey. The 8 m base records `unverified`, because LINZ states no vertical datum for it.

## National elevation (`elevation-nz`) and `2026.11-nz10` (2026-11-03 12:38:25Z)

- **Build:** all 459 z10 cells, from 09:04Z to 12:28Z, with no failures. Tier 2 was paused for that time and then resumed by itself.
  - Sources: 10,383 downloads, 136.0 GB, about 11.1 MB/s. That is 9,992 LiDAR 4 m overviews plus all 449 tiles of the 8 m base. All were deleted after use; scratch peaked under 10 GB.
  - Cell wall time totalled 25 minutes, so downloads set the pace.
- **Output:** 4.37 GB for 273,927 km² of valid z13 area (16.0 KB/km²); 84 of the 90 locked sources drew pixels.
  - z10: 459 tiles, 0.09 GB. z11: 1,585, 0.31 GB. z12: 5,784, 1.00 GB. z13: 22,007, 2.97 GB.
  - The z5–9 overview holds 141 tiles (24.3 MB) at z9.
  - The layer JSON is 127,700 bytes.
- **`2026.11-nz10`** (retaining `nz9`) adds national elevation to everything in `nz9`.
  - The trial store passed `ReleaseStoreTest` (5 layers, 4,610 objects, 1 dataset), and so did the live store (4,611 objects).
  - A Ruapehu z13 tile (8091/5069, 193,818 bytes) and a z6 overview tile return 200, byte-identical locally and through the tunnel. The Ruapehu tile spans 1,545.4–2,789.0 m (the summit is 2,797 m, at about 7 m pixels) with no gaps.

## Elevation cell size (measured 2026-11-04): kept at z10

The lead asked whether smaller `elevation` cells would cut the cost of an offline area: a 7.3 × 7.7 km area in Abel Tasman costs 48.4 MB of elevation.
- **Method:** per-tile sizes were read from all 459 `nz10` cell archives (29,835 tiles), and every cell zoom was re-cut on paper.
- **Sample:** 400 random 7.5 km squares, each anchored on a z13 tile with heights.
- **Why the overview matters:** `Planning.kt` adds a layer's whole overview to an area whose zooms reach below the cell zoom. The overview holds every zoom below the cell zoom, so a finer cell zoom moves whole levels into it.

| Cell zoom | Cells | Overview (paid once by the first area) | Cells for a 7.5 km area: median / p90 / max | First area (median) | cells.json |
| --- | ---: | ---: | --- | ---: | ---: |
| 10 (now) | 459 | 34 MB | 15.7 / 33.6 / 69.5 MB | about 50 MB | about 78 KB |
| 11 | 1,585 | 121 MB | 6.3 / 14.6 / 19.7 MB | about 127 MB | about 269 KB |
| 12 | 5,784 | 431 MB | 3.0 / 5.4 / 9.5 MB | about 434 MB | about 983 KB |

- **Decision:** not re-cut. With today's client, a smaller cell zoom makes the first area 2.5–9× larger.
- **What would work:** a re-cut to z12, which only copies lossless tiles (no re-encoding or rebuild, roughly 15 minutes of I/O), paired with an app change. For a DEM layer an area would fetch only the handful of z5–z11 tiles covering it by tile URL, instead of the whole overview, or would skip offline relief at low zooms.
- **Expected per-area cost with both:** about 3 MB of cells (5.4 MB at p90) plus 1–2 MB of low-zoom tiles.
- This is item 4 of the production plan, waiting for the app change.

## `2026.11-nz11` (2026-11-03 18:08:05Z, 07:08 NZDT on 4 November)

- **New dataset `places`** (NZ Gazetteer place names, [gazetteer.md](gazetteer.md)), alongside `doc`.
  - Built from `gaz.csv` (20,963,423 bytes, 54,736 name records, SHA-256 `f8efdcc3…`), which LINZ offers for re-use. Pinned in `tooling/maps/lock/gazetteer-2026-11-04.json`.
  - 45,732 features: 18,586 with an official name, 2,788 with alternative names.
  - The GeoJSON is 11,946,250 bytes, 1,068,950 bytes gzipped. A rebuild from the lock is byte-identical.
- **Elevation metadata** now carries review findings #25, #26 and #28: the corrected resampling and level-by-level wording, and the name "Elevation (DEM)". Tiles are unchanged.
- **Aerial:** 1,871 cells.
- **Trial store:** `ReleaseStoreTest` passed (5 layers, 4,775 objects, 2 datasets, `places 45732`).
- **Live store:** passed with 4,778 objects. The legacy client (`DatasetCompatibilityTest`) verifies `nz11` and the current client sees `doc` and `places`.
- **Over HTTP:** the places object returns 200 locally and through the tunnel, with a strong ETag, no `Content-Encoding` and identical bytes. Unpacked, it hashes to the lock's output SHA-256.

## `2026.11-nz12` (2026-11-03 19:08:48Z, 08:08 NZDT on 4 November)

- **`places` rebuilt** after the Gazetteer review (findings #30–#46 in coverage-review.md).
  - Undersea and offshore features are decided per feature, with a 5 km distance-to-land test. Features LINZ describes as undersea count as seafloor; harbour banks, coastal reefs and fiord basins are kept; sea and marine-area labels are always kept.
  - Primary names rank official, recorded, collected, then original Māori or Moriori. Replaced names appear only in `alt`. Features with no name in use are dropped.
  - Totals: 45,646 features (18,666 official, 534 offshore features dropped). The GeoJSON is 11,922,066 bytes, and a rebuild from the lock is byte-identical.
  - `nz11` carried the pre-review build: 45,732 features, including Antarctic and offshore names, and replaced names as primaries.
- **Aerial:** 1,903 cells. Elevation, Topo50, satellite and `doc` are unchanged.
- **Trial store:** `ReleaseStoreTest` passed (5 layers, 4,803 objects, 2 datasets, `places 45646`).
- **Live store:** passed with 4,807 objects. The legacy client verifies `nz12` and the current client sees `doc` and `places`.
- **Over HTTP:** the places object returns 200 and is byte-identical locally and through the tunnel. Unpacked, it hashes to the lock's output.

## Tier 2 complete and `2026.11-nz13` (2026-11-07 03:39:46Z)

- **Build:** all 3,935 tier-2 cells, from 2026-11-02 09:14Z to 2026-11-07 03:20Z. Elevation and the other queued plans paused it for part of that time.
  - Output: 228.3 GB for 201,931 km² of imagery, or 1.13 MB/km².
  - Cell wall time totalled 88.1 hours. Recent rates were 25–39 cells an hour on dense surveys, against about 45 earlier.
  - All plans downloaded about 6.2 TB from 2026-11-02 to the end of tier 2.
- **Aerial totals:** 5,025 cells, 279.5 GB, 1.10 MB/km² of imagery (254,569 km², including water inside surveys), 127 sources. The served layer JSON is 146,990 bytes (limit 256 KiB) and its cell list 971,644 bytes; the publish config behind them is 164,286 bytes, with a 1,271,817-byte cell input.
- **`2026.11-nz13`** (retaining `nz12`) changes only aerial.
  - The trial store and the live store both passed `ReleaseStoreTest` with 5 layers, 7,929 objects and 2 datasets. The legacy client verifies `nz13`, and the current client sees `doc` and `places`.
  - A new Gisborne z16 tile (65064/40408, 52,969 bytes) returns 200 as `image/avif`, byte-identical locally and through the tunnel.
  - A publish now takes 14 min. The store's objects hold 269 GB, and publishing `nz13` used 161 GB of disk. Objects are rewritten rather than shared with `coverage/cells` (261 GB), so aerial is stored twice. Reflinks cannot share them: `tileserver/src/cells.rs` rewrites each cell through the canonical object writer, so an object's bytes differ from its cell's, and the tile data sits at different offsets. This was fixed on 2026-11-10; see "Storage" below.

### Land coverage (measured 2026-11-07)

Earlier percentages divided imagery area by 268,000 km². Imagery includes water, so they run high: `nz13` would read 95%. This measure uses the alpha of every national elevation z13 tile, which has heights on land and lakes and none over the sea, summed per z12 aerial cell. It counts a cell's whole land area, so it is an upper bound where imagery does not fill a cell.

| Aerial cells | Cells | Land km² | Share of land |
| --- | ---: | ---: | ---: |
| Tier 1 | 1,090 | 50,472 | 18.4% |
| Tier 2 | 3,935 | 192,769 | 70.4% |
| Tier 3 (building) | 1,080 | 30,028 | 11.0% |
| No aerial plan | 18 cells' land | 659 | 0.2% |
| **Total** | | **273,927** | |

- `nz13` holds tiers 1 and 2: **at most 88.8% of land**.
- 332 tier-3 cells contain no land by this measure, so they hold only imagery over water.
- At 1.1 MB/km², tier 3's land suggests roughly 33 GB (an estimate, not a measurement).

### Incident: 12 failed cells, 2026-11-06 (all rebuilt on retry)

| Cells | Error | Cause | Fix |
| --- | --- | --- | --- |
| 7, Hawke's Bay 2024–25 | `items are not on one pixel grid` | Item origins differ by up to 0.25 mm, which failed a 0.001 px check | Tolerance is now 1 mm at any pixel size (`500234d`). Cells that passed before snap to the same pixels, so no `RENDER_VERSION` bump |
| 4, Masterton and Gisborne | `TimeoutError` (30 min block limit) | Probably memory stalls; not proven | See below |
| 1, Gisborne | `BrokenProcessPool` | One `SIGBUS` (`BUS_ADRERR`) inside libavif while encoding; cause unknown | Retried; no recurrence by the end of tier 2 |

- **Memory:** at 3.5 days of uptime the main worker process held 7.1 GB, putting the service at 14.8 GB against `MemoryHigh` (14 GiB, 15.0 GB). System swap was full, and the service was stalling 9–26% of the time.
- **Fix:** the worker now exits at a cell boundary above 3 GB, and systemd restarts it 60 s after the in-flight downloads finish; measured gaps reached 12 minutes. It reached 3 GB within 27 minutes and eight dense cells of the first restart, so this is not a slow leak. The cause of the growth is still unknown.
- **Result:** all 12 cells rebuilt in under 5 minutes each. There were no failures in the 201 cells built after them, across six recycles.
- **Disk:** btrfs reports no device errors. SMART was not readable without root. `codeslop` also hit a `SIGBUS` at 23:53 NZDT on 2026-11-06, which may be unrelated.
- **Monitoring gap:** the session's scheduled check-ins did not fire, so these failures went unnoticed for about 21 hours. Only failed cells were affected, because the worker carries on and retries them.

## Tier 3 complete and `2026.11-nz14` (2026-11-08 11:35:20Z)

- **Build:** all 1,080 tier-3 cells, from 2026-11-07 04:03Z to 2026-11-08 11:11Z, with no failures and 29 worker recycles. The workstation was off for about 8 hours overnight, and the service resumed by itself.
  - Output: 35.9 GB, 2.81 million tiles, 1.20 MB per km² of land. The estimate above was 33 GB.
  - Cell wall time totalled 16.6 hours. The downloads were 1.4 TB in 28,445 items.
  - Over the last hours, about half the elapsed time was spent waiting for sources: items averaged 215 s against 30–40 s earlier, about 13 MB/s overall. The cause (connection or S3) was not found.
- **Aerial totals:** 6,105 cells, 315.4 GB, 127 sources. The served layer JSON is 146,991 bytes (limit 256 KiB) and its cell list 1,180,137 bytes; the publish config behind them is 164,286 bytes, with a 1,545,057-byte cell input.
- **`2026.11-nz14`** (retaining `nz13`) changes only aerial.
  - The trial store and the live store both passed `ReleaseStoreTest` with 5 layers, 9,009 objects and 2 datasets. The legacy client verifies `nz14`, and the current client sees `doc` and `places`.
  - A new Wellington z16 tile (64836/40964, 45,374 bytes) returns 200 as `image/avif`, byte-identical locally and through the tunnel.
  - A publish took 18 min and used 26 GB of disk. The store's objects hold 302 GB.

### Land covered by imagery (measured 2026-11-09)

The tier table above counts a cell's whole land area, so it is an upper bound: 99.8% for all three tiers. This measure replaces it. For every national elevation z13 tile (22,007) it intersects the elevation alpha with the aerial alpha of the same tile, sampled at 128×128 (about 30 m), across 23,275 aerial z13 tiles. The script is `tooling/coverage/land_coverage.py`.

"Land" here is the national elevation footprint: land, lakes and rivers, and any coastal pixels the DEM marks valid. Its 273,927 km² is 2.2% above the round 268,000 km² used earlier, and the difference was not broken down.

- **Land with aerial imagery: 270,603 of 273,927 km², or 98.8%.** The land total matches the earlier measure.
- **Without aerial imagery: 3,324 km²**, mostly in four z8 boxes: 167.3–168.8°E 44–45°S (northern Fiordland, 1,003 km²), 168.8–170.2°E 43–44°S (South Westland, 700 km²), 170.2–171.6°E 43–44°S (Aoraki/Mackenzie, 644 km²), 171.6–173.0°E 41–42°S (Kahurangi/Buller, 508 km²). Places are inferred from the boxes.

### Why the gap has no aerial imagery (measured 2026-11-10)

The gap pixels, on a 0.005° grid (17,143 points, 3,324 km²), were tested against the capture areas of all 277 South Island and national RGB collections in `s3://nz-imagery` (from `catalog.json`; 761 RGB collections nationally), not only the 127 in the lock.

- **No survey in the lock has pixels over any of it.** Every point lies inside the 10 m satellite mosaics, which are already the fallback. By capture area, 12 locked surveys touch 61 km² of it but have no pixels there, probably because capture areas are generalised outlines (not checked).
- **Outside the lock, almost all of it is historical scanned film.** These are the Crown aerial surveys (`SN…`), which LINZ's basemaps aerial config leaves out, and so the lock does too.
  - Surveys outside the lock cover 2,869 km² by capture area, and film alone covers 2,866 km². Of the 2,869 km², 1,584 km² is covered by a survey from 1990 or later and 653 km² by one from 2000 or later.
  - The biggest are SN9065 (1990, 0.75 m) at 922 km², SN8321 (1984–85, 0.375 m) at 877 km² and SN8595 (1986–87, 0.96 m) at 830 km².
  - Rural surveys outside the basemaps config cover 65 km², mostly Tasman 2001–02 at 1 m (43 km²).
  - 449 km² lies inside no aerial capture area at all, locked or not.
- **The 1980s–1990 film is greyscale.** Sampled COGs of SN9065 and SN8321 have equal R, G and B (mean difference 0.02).
- **One colour candidate: SNC50452, Tasman / West Coast 2004–05, 0.64 m** (mean |R−G| 9, |G−B| 16).
  - It covers 609 km² of the gap, all in Kahurangi (172.0–172.75°E, 41.0–41.75°S), under CC BY 4.0.
  - Adding it under every modern survey would raise land coverage to about 99.0%, with 21-year-old imagery labelled by its dates.
  - The user chose to add it on 2026-11-10; see the `nz15` entry below.

## Kahurangi 2004–05 survey and `2026.11-nz15` (2026-11-10 08:59:03Z)

- **Decision (user, 2026-11-10):** add the colour SNC50452 survey (Tasman / West Coast 2004–05, 0.64 m, CC BY 4.0) beneath every other survey, so it draws only where none of them does. Its tiles are labelled with its own dates and resolution and stop at z16 (`nominal_max_zoom(0.64)`).
- **Lock `aerial-2026.11b`:** the pinned `aerial-2026.11` with its 130 surveys unchanged, plus this one at priority −1 (`lock.py --extend`). Reading the current basemaps config instead would have pulled in surveys published since.
- **Plan `aerial-kahurangi-2004`:** the 177 z12 cells under its capture area (`coverSurveys`), with every survey drawing.
  - 82 got new build keys because planning includes the new survey in them, and it drew pixels in 57. In the other 25 it was planned only because planning grows its footprint by about 20 m at the edges of the surveys above it, so they were rebuilt with no visible change. That is why the count was well above the dozen first estimated.
  - The other 95 kept their keys and were not rebuilt. 4 cells were new.
- **Build:** 06:31–08:18Z, no failures, 6 worker recycles. Cell wall time totalled 1.52 h, and the cells hold 2.43 GB. Downloads were 681 items (78.4 GB), of which 103 came from the new survey.
- **Land with aerial imagery: 271,211 of 273,927 km², 99.01%** (`land_coverage.py`), up 608 km² against the 609 km² predicted from the capture area. The Kahurangi/Buller box has left the largest gaps.
- **Aerial totals:** 6,109 cells, 315.7 GB, 128 sources. The served layer JSON is 148,323 bytes (limit 256 KiB) and its cell list 1,183,317 bytes.
- **`2026.11-nz15`** retains `nz14` and changes only aerial. It also carries the layer's new name ("Aerial imagery") and description.
  - The trial store and the live store both passed `ReleaseStoreTest` (5 layers, 9,013 objects, 2 datasets). The legacy client verifies `nz15`, and the current client sees `doc` and `places`.
  - The former-gap tile z15/32064/20483 (172.27°E, 41.005°S) was empty (204) in `nz14`. In `nz15` it returns 200 `image/avif`, 78,954 bytes, byte-identical locally and through the tunnel, and shows colour forest.
  - The live publish took 26 min 42 s. Free disk did not drop (383 GB before, 384 GB after) because dropping `nz13` freed about as much as the new objects took. The store's objects hold 304 GB.

## Storage (2026-11-10)

**Serving takes 326 GB.** The tile store holds `nz15` and the retained `nz14`, plus 220 MB of Docker images (server 122 MB, tunnel 98 MB).
- `nz15` alone is 324.0 GB: aerial 315.7 GB, elevation 4.41 GB, Topo50 2.91 GB, satellite 0.55 GB and OSM 0.38 GB. Keeping `nz14` adds 1.6 GB, because the two releases differ in only 110 aerial cells.
- **Aerial by zoom:**

  | Zoom | Size | Tiles | Average tile |
  | --- | --: | --: | --: |
  | z18 | 109.5 GB | 13.4 million | 8 KiB |
  | z17 | 108.1 GB | 5.2 million | 20 KiB |
  | z16 | 65.3 GB | 1.4 million | 45 KiB |
  | z15 | 24.7 GB | 0.36 million | 67 KiB |
  | z12–14 | 8.0 GB | 0.12 million | 64–66 KiB |

  z17 and z18 are over two-thirds of the store, and z18 is large because of its tile count, not its quality.

**Build cells no longer duplicate the store** (`prune_cells.py`, see coverage-pipeline.md).
- All 7,173 published cells' objects were recorded after their tile lists matched the build files.
- 6,109 aerial build files (315.7 GB) were deleted, plus 1,248 build files no plan uses (6.7 GB): 547 old 4:4:4 Topo50 cells with their side files, 48 old satellite cells and 58 aerial cells replaced since.
- `/home` free space went from 382 GB to 683 GB. The build-cell folder is down to 7.9 GB.
- `bushline-tiles gc --delete` then removed 7 unreferenced objects and the metadata of retired releases `nz1`–`nz13` (139 files, 20.7 MB). The old Topo50 trial store (650 MB) was deleted.
- **Restart incident:** after the prune, the restarted worker rebuilt one `tasman-measure` cell that a later plan replaces, and started on 50 replaced `aerial-tier1` cells. Those had counted as done only because their old build files existed. It was stopped within a minute of starting. The worker now skips cells a later queued plan replaces, as publishing already did, and the restart showed 0 pending in every plan.

## Height data size (measured 2026-11-10)

**Elevation layer** (Terrain-RGB, lossless WebP, 0.1 m steps, up to z13, about 7 m pixels). 53 random z13 tiles were re-encoded. Errors are against the current tile: the largest height error, the RMS height error, and the mean and 99th-percentile difference of a standard hillshade (315°, 45°) in 0–255 levels.

| Encoding | Size | Max | RMS | Shade mean | Shade p99 |
| --- | --: | --: | --: | --: | --: |
| Current: lossless, 0.1 m | 100% (133 KiB/tile) | 0 | 0 | 0 | 0 |
| Lossless, 0.5 m steps | 66% | 0.2 m | 0.14 m | 1.7 | 6 |
| Lossless, 1 m steps | 53% | 0.5 m | 0.29 m | 3.4 | 12 |
| z12 maximum (lossless, 0.1 m) | 34% | 54 m | 1.4 m | 5.2 | 35 |
| z12 maximum, 0.5 m steps | 24% | 54 m | 1.4 m | 5.6 | 35 |
| JPEG XL lossless 16-bit grey | 78% | 0 | 0 | 0 | 0 |
| JPEG XL lossy 16-bit grey, d=0.05 (its finest lossy setting) | 8% | 11 m | 0.61 m | 6.0 | 28 |
| AVIF 12-bit grey, 1 m units, q98 | 8% | 12 m | 0.79 m | 8.5 | 35 |
| AVIF 12-bit grey, 1 m units, q90 | 2% | 42 m | 2.1 m | 13.2 | 64 |

- Viewed as hillshade:
  - 0.5 m steps show faint terracing on the Canterbury Plains.
  - JPEG XL smears stopbanks and ponds.
  - z12, drawn the way MapLibre draws a DEM, matches on flat ground but softens alpine ridges at close zoom; z11 is too soft.
- Lossy codecs damage shading more than their height error suggests, because shading amplifies slope errors at cliffs.
- 432 of the 459 cells contain LiDAR, so keeping z13 only where LiDAR exists would save almost nothing.
- MapLibre's `raster-dem` needs lossless Terrain-RGB or Terrarium, so any greyscale codec would need the app's own decoder.

**toporender relief shade** (LINZ's 10 m relief rasters; toporender stores them as raw 8-bit plus zstd). All 446 sheets:

| Encoding | National size | Mean error | p99 error |
| --- | --: | --: | --: |
| Raw 8-bit + zstd -19 (current) | 705 MB | 0 | 0 |
| AVIF greyscale 4:0:0, q50 | 51 MB | 0.64 levels | 3.7 levels |
| AVIF greyscale, q35 | 31 MB | 0.96 levels | 5.0 levels |
| 20 m, AVIF q50 | 23 MB | 1.15 levels | 6.7 levels |

The error columns come from sheets BP25, BW17 and BX20, measured in 0–255 grey levels before the relief is printed as a light tint. On those sheets, lossless WebP was 72% of the current size, and JPEG XL at d=2 was 10.5% with a mean error of 0.53 levels.
