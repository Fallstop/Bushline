# National coverage pipeline

`tooling/coverage/` builds national layers for the self-hosted tile server from bulk open-data sources. Progress, measurements and failures are in [coverage-progress.md](coverage-progress.md). The tile contract is [tile-api.md](tile-api.md); server assembly is [tile-server.md](tile-server.md).

## Inputs and the lockfile

`lock.py NAME` writes `tooling/coverage/lock/NAME.json` (committed). It pins:

- the `linz/basemaps-config` commit and SHA-256 of `config/tileset/aerial.json`. Its layer order is the survey priority; later layers draw on top. Its `minZoom` (256 px tiles) is shifted down by one for Bushline's 512 px tiles.
- each matched RGB EPSG:2193 STAC collection in `s3://nz-imagery`: collection URL and SHA-256, capture-area URL and SHA-256, true resolution (`gsd`), NZ capture interval, licence, and `providers` split into licensors, producers and hosts. Only CC BY 4.0 collections are accepted.

Collection links carry each item's `file:checksum`, and items carry each COG's, so a pinned collection pins every source byte transitively. Item metadata is fetched on demand and verified against these hashes; fetched metadata is cached under `STATE/meta`. Basemaps layers whose names differ from their STAC slug are mapped explicitly in `lock.py`; unmatched layers are recorded in the lock.

`STATE` is `~/.local/share/bushline/coverage` (override with `BUSHLINE_COVERAGE_DIR`). Nothing under it is committed.

## Planning

Regions (`tooling/coverage/regions/*.json`) list z12 cells. `plan.py REGION` writes `STATE/plans/REGION.json`. For each cell:

1. Candidate surveys: aerial collections finer than 5 m whose capture area meets the cell. The 10 m satellite mosaic is a separate layer.
2. Per zoom, a survey is *active* from its shifted basemaps `minZoom` and *drawn* up to its nominal maximum zoom: `18 − ceil(log2(resolution / 0.25 m))`. 0.25 m and finer reach z18. That is a 1.02–1.23× resample at NZ latitudes, the fixture precedent the user accepted. 0.3–0.5 m stop at z17, 0.75–1 m at z16 (the user confirmed keeping 0.3 m at z17 on 2026-11-02). Nothing is upsampled beyond that step.
3. Hidden-survey pruning: a survey is dropped from a cell where higher-priority active surveys' capture areas cover it at every zoom. Hiders are shrunk and the survey grown by 2×10⁻⁴° (about 20 m) first, so generalised capture areas cannot drop visible pixels.
4. Items are the survey's STAC items meeting its visible area. The read level is the coarsest COG level still finer than the pixels of the finest zoom rendered (`max(top, block zoom)`) at the cell's southern edge. For example, 0.075 m reads its first overview (0.15 m) for z18.
5. Cells are ordered by tier, then Hilbert index, so neighbouring cells reuse cached sources.

Tiers come from `tiers.py` and DOC open data (CC BY 4.0, used only to order work, never to clip imagery). Snapshots are fetched with geometry generalised to about 100 m into `STATE/doc/<snapshot>`.
- Tier 1: national parks (`S4_NATIONAL_PARK` in DOC Public Conservation Land), plus 2 km around tracks whose `WEB_CATEGORY_TRACK` is "Great walk/easy tramping track". DOC has no dedicated Great Walk flag; the buffer also catches Great Walks outside national parks, such as Lake Waikaremoana in Te Urewera.
- Tier 2: all other public conservation land.
- Tier 3: everything else with imagery.

Regions with `"cover": "tiers"` select every cell of the listed tiers that meets the layer's capture areas.

## Rendering a cell

`cell.py` renders the cell's 64 z15 blocks in parallel worker processes. In each block, each survey is warped once at its finest drawn zoom ≤ z17 with GDAL `average`, or `cubic` where the target pixel is finer than the source. A survey that reaches z18 is warped again at z18. Coarser zooms are exact float 2×2 box averages of those arrays, never of decoded AVIF. z14–z12 are box-averaged in the parent from per-survey z15 mosaics.

Compositing, per zoom, highest priority first: a survey claims its full-support pixels wherever it is active. It draws them only up to its nominal maximum zoom; above that its claim stays transparent rather than exposing older imagery underneath or upsampling. Consequences: capture dates stay consistent across zooms, and z18 has holes where the top survey is coarser than 0.25 m. The app fills those holes client-side (user-approved 2026-11-02): `LayerSources` adds `imagery-fallback`, the same aerial tile URLs capped at `maxzoom` 17, drawn directly beneath aerial. MapLibre stretches the z17 tile under transparent z18 pixels. Nothing extra is stored; z17 tiles usually come from the HTTP cache or installed cells. Where even z17 is empty (0.75–1 m surveys stop at z16), the satellite base shows.

Alpha is binary and means full support. GDAL's alpha-aware resampling averages only valid source pixels and would mark partly covered pixels opaque. So the alpha band is also warped as plain data with `min`, and a pixel is kept only if every contributing source pixel is valid. Each survey mosaic VRT has a 2-pixel border of empty pixels, so pixels overhanging the mosaic edge also fail. A box-averaged parent is valid only if all four children are. RGB under alpha 0 is black because Android 16's AVIF decode otherwise bleeds hidden colour at edges. Encoding uses the user's graded schedule from `tooling/native-imagery/common.py`: z18 q35, z17 q50, z16 q65, z15 and coarser q80, with AOM speed 8, 8-bit 4:2:0, full range and lossless alpha. Every tile is decoded back and its alpha checked. Cells are written with the deterministic PMTiles writer from `tooling/native-imagery`.

## Build keys and reuse

`cell.build_key` hashes:
- the layer spec and cell;
- `cell.RENDER_VERSION`;
- the PMTiles writer's SHA-256;
- the libavif, codec, GDAL and NumPy versions;
- the encoder options and per-zoom quality;
- tile size;
- each survey's ID, priority, zoom range, read level and ordered item SHA-256s.

A cell whose key is already in `state.db` is not rebuilt. When a lock update changes only some collections, only cells using them get new keys. `assemble` rewrites each cell through the same canonical writer, so an unchanged cell keeps its object hash across releases and phones skip it.

`RENDER_VERSION` replaces hashing the source files, so refactors that do not change output do not force a national rebuild. A golden test in `test_coverage.py` renders a synthetic two-survey cell and fails if its bytes change while `RENDER_VERSION` stays the same. Rebuilding a real cell (Abel Tasman 4016/2559) also reproduced its object byte for byte.

## Layers

| Layer | Spec (min / cell / block / max zoom) | Sources | Overview |
| --- | --- | --- | --- |
| `aerial` | 12 / 12 / 15 / 18 | every lock survey finer than 5 m | none: the satellite base covers lower zooms |
| `satellite` | 0 / 8 / 10 / 12 | `new-zealand-2025-2026-10m` (`regions/satellite-nz.json`, `cover: capture`) | `overview.py` box-averages the saved z8 composites down to z0 |
| `topo50` | 8 / 10 / 12 / 13 | every Topo50 sheet in `lock/topo50-*.json` (`regions/topo50-nz.json`, `cover: sheets`); see [Topo50](#topo50) | `overview.py` box-averages the saved z10 composites down to z8 |

z12 is the satellite's finest zoom because its pixels are 13–16 m at NZ latitudes, against a 10 m source; z13 would upsample. The app draws `satellite` directly beneath `aerial` (layer `imagery-satellite-raster`, sharing the aerial basemap's visibility). Aerial gaps therefore show the national base, and MapLibre overzooms satellite z12 client-side.

## Acquisition

`fetch.py` reads `https://nz-imagery.s3.ap-southeast-2.amazonaws.com/` (the registry's bulk channel; never LINZ Basemaps tiles):

- **Whole COG** when a survey is read at native resolution: 8 MiB ranges in a shared pool of `BUSHLINE_COVERAGE_STREAMS` (default 48) connections. The Sydney route limits each connection but scales with connections; see measurements. Ranges are written into a preallocated `.part` file with a durable chunk map and pinned to the object's ETag with `If-Match`. The file is activated only after its whole-file SHA-256 matches STAC.
- **Sparse overview copy** when a coarser level suffices: the TIFF header/IFDs plus that overview's contiguous tile bytes, written at their original offsets. Every range reads one pinned S3 `versionId` with `If-Match`. A whole-file checksum cannot cover a partial copy, so the object's `x-amz-meta-multihash` (which LINZ sets on all but some 2024-era uploads) must equal the locked SHA-256. Without it, the worker downloads and SHA-256-checks the whole object instead.
- **Seeds** (`BUSHLINE_COVERAGE_SEEDS`, colon-separated directories) are pre-existing full copies, used in place after a SHA-256 check and never deleted.

Sources live in `STATE/scratch` and are deleted once no pending cell needs them. Original imagery is not retained.

## Service, pause switch and limits

`tooling/coverage/ctl.sh`:

```sh
ctl.sh install          # systemd user unit for this checkout (linger is on, so it survives reboots)
ctl.sh queue PLAN...    # plans to process, in order; the worker re-reads the queue when idle
ctl.sh start | stop
ctl.sh pause | resume   # soft pause before the next download or cell
ctl.sh status
```

The unit runs `nice 19`, idle I/O class, `CPUQuota=800%`, `MemoryHigh=14G`, `MemoryMax=16G`, `Restart=always`. Environment overrides go in `STATE/control/env`:

- `BUSHLINE_COVERAGE_WORKERS` (8 processes)
- `BUSHLINE_COVERAGE_STREAMS` (48)
- `BUSHLINE_COVERAGE_DOWNLOADS` (8 files)
- `BUSHLINE_SCRATCH_MAX_GB` (200)
- `BUSHLINE_MIN_FREE_GB` (300)
- `BUSHLINE_COVERAGE_LOOKAHEAD` (3 cells)
- `BUSHLINE_WORKER_RECYCLE_GB` (3; `worker.py serve` exits at a cell boundary above this and systemd restarts it)
- `BUSHLINE_COVERAGE_SEEDS`

The worker pauses itself when `/home` free space drops below the minimum, and stops prefetching when scratch exceeds its budget.

A cell is done only after its archive is fsynced, renamed to its SHA-256 name and its row committed to `STATE/state.db` (WAL, `synchronous=FULL`). A crash or stop loses at most the cell in progress. Partial downloads resume from their chunk maps. Failures are logged in the `failures` table and retried on the next start.

## Publishing

`publish.py RELEASE --retain PREVIOUS` writes a cells manifest and layer config per raster layer from `state.db` (Topo50: see [Topo50](#topo50)). The config carries per-survey sources with licensors, producers, NZ-local capture dates, true resolution and the pinned collection hash. It then runs `bushline-tiles assemble` with the OSM and Topo50 configs. Per-cell `sourceIds` are the surveys that drew at least one pixel in that cell.

Attribution follows LINZ's rule for imagery it hosts but does not own (verified 2026-11-02):

- Each source carries `"Sourced from the LINZ Data Service [(layer URL)] and licensed by <licensors> for reuse under CC BY 4.0"`, plus a link to LINZ's attribution guide.
- The layer string names licensors only and states that Bushline modified the data. Producers and LINZ are not copyright holders.
- Satellite adds "© Planet" and the Copernicus Sentinel modified-data notice. A release publishes exactly the build keys of the queued plans (`STATE/control/queue`; a later plan wins for a shared coordinate). Each planned cell's current key is looked up in `state.db`; cells not yet built under that key are left out, and so are empty ones (for example, after a re-lock removes a cell's only survey). Nothing resurfaces from older builds. Keep a plan queued for as long as its cells belong in releases. The worker follows the same rule and skips a cell that a later queued plan replaces, logging it as `replaced`.

`assemble` accepts `"cells": "<manifest>"` instead of `"input"`. It validates every tile against its cell and the layer's source IDs, then reuses the canonical object writer. `bushline-tiles gc [--delete]` removes objects no current or retained release references, and the metadata folders of releases that are neither. It refuses within 10 minutes of a pointer change.

### Storing aerial once

`assemble` rewrites each cell into a store object holding the same tiles, so the build file and the object used to double the space. Re-assembling from an object reproduces it byte for byte (checked 2026-11-10).
- **After assembling,** `publish.py` records each planned aerial cell's object in its `state.db` record (`object`, `objectBytes`). It records only when the object is in the live store (`BUSHLINE_LIVE_STORE`, default `~/.local/share/bushline/tiles`), and only after checking that its tile list (ids and lengths) matches the build file's.
  - A trial publish into a copy of the store (`BUSHLINE_DATA_DIR`) therefore records nothing new. Run `prune_cells.py record RELEASE` after the live publish, or let it record itself.
  - Other layers get no objects: their overviews are built from the cells' `.npz` side files, so their build files stay.
- **`prune_cells.py prune [--dry-run]`** needs the worker paused (`ctl.sh pause`) and holds the publish lock (`STATE/control/publish.lock`), which `publish.py` holds for its whole run. It deletes:
  - aerial build files whose recorded object is in the current or a retained release;
  - build files of any layer that no queued plan uses and that are over an hour old. Overview files are kept.
- **Afterwards,** `base.cell_file` gives a cell's build file, or once that file is pruned, its object in the live store. Publishing, `land_coverage.py` and the worker's done check all use it. A cell whose file and object are both gone counts as not built, so the worker rebuilds it if a plan still needs it.
- **`pmdir.py`** reads PMTiles directories with either internal compression. The `pmtiles` Python reader assumes gzip, but store objects are uncompressed.

Before publishing, verify that the app parses the release (shared tileapi tests or a cross-check against real server output). Publication remains a manual step.

## Topo50

`topo50_lock.py`, `topo50.py` (claims, planning, keys, encoding) and `topo50_render.py` build the national `topo50` layer from LINZ's Topo50 GeoTIFF sheets ([layer 50767](https://data.linz.govt.nz/layer/50767-nz-topo50-maps/), CC BY 4.0). The encoding was measured in [topo50-codec.md](topo50-codec.md).

### Lock

`topo50_lock.py NAME` writes `lock/NAME.json`:

- **Sheet list.** LINZ's map chooser index, `https://www.linz.govt.nz/api/charts/topo?_format=json&type=853` (the JSON behind the website's Topo50 map chooser; no key). It lists every sheet with its footprint polygon. The lock records the index's SHA-256.
- **Chatham Islands excluded.** The six sheets CI01–CI06 lie across the antimeridian, which Bushline's NZ bounds and planning do not handle. They are listed under `index.excluded`.
- **Footprints.** The index polygons, transformed to NZTM. Every corner is within 0.45 m of a whole metre and every edge is grid-aligned; the lock stores the rounded rings. Every footprint is a 24 × 36 km rectangle; 15 index rings carry extra collinear vertices. Regular sheets match `stac.sheet_bounds` exactly. The 41 extended or combined sheets (`BM25ptBN25`, `AX32ptsAX31AY31AY32`, `CJ07CK07`, …) are the same size but off the grid.
- **Editions.** The newest `<code>_GeoTifvM-mm.tif` on the bulk channel `static.topo.linz.govt.nz`, found by HEAD from the newest candidate down: majors 3 to 1, minors 15 to 0, and upwards past a hit at the top of the window. Superseded editions are sometimes still present (BX15 v1-08, BH34 v1-05), so the first hit from the top wins. A hit at major 3 stops the lock. Probes run 8 at a time, with retries and backoff. Each sheet's page on linz.govt.nz names the same edition; five pages checked by hand agreed. A crawl of all pages is not possible: after a short burst, linz.govt.nz answered 403 to every page request for over an hour, whatever the user agent, while the JSON index stayed available.
- **Bytes.** Each GeoTIFF is downloaded once into `~/.local/share/bushline/sources/topo50/` (outside the repo), with If-Match on the probed ETag and resumable `.part` files. The lock records its URL, edition, bytes, ETag, Last-Modified (the file's HTTP date, not a survey date), SHA-256, raster bounds and size. A footprint must lie inside its raster. Re-runs reuse the crawl and verified files.

`lock/topo50-2026-11-02.json` (crawled 2026-11-02 09:39 UTC):

- 445 sheets (451 in the index, less the six Chatham sheets): 373 at edition v1, 72 at v2.
- 41 sheets are off the regular grid (extended or combined).
- Every GeoTIFF is 5671 × 8505 px RGB, uncompressed: 144,699,046 or 144,699,048 bytes, **64,391,076,236 bytes (64.39 GB) in total**.
- Last-Modified dates run from 2022-07-11 to 2026-10-01.
- BQ31, BX15 and BH34 have the SHA-256s measured independently in the codec comparison.
- Download: 63.96 GB was fetched (the three codec sheets were already local), from 22:40 to 00:35 NZDT on 2026-11-02/03, at 6 and then 8 connections, alongside the production aerial build's ~15 MB/s. That is about 9 MB/s overall. Single connections ran at 0.5–1.1 MB/s.

### Claims and planning

Sheets overlap: 41 pairs in the lock. Each `pt` sheet repeats part of a neighbouring square that has its own sheet (for example `BM25ptBN25` covers 288 km² of BN25), and the `pts` sheets overlap two or three neighbours. `topo50.claims` splits the union of footprints into disjoint claims, deterministically:

1. A sheet's home squares are the sheet codes before `pt`/`pts` in its name (`BM25` for `BM25ptBN25`, both squares for `CJ07CK07`). Each sheet first claims its footprint inside its home squares. Home squares never overlap.
2. Extensions then claim what no home part covers, in sheet-code order.

So the regular sheet of a square wins over an extension into it. Because claims are disjoint, compositing is a sum and does not depend on sheet order.

`regions/topo50-nz.json` (`"cover": "sheets"`) plans every z10 cell that meets a claim; `regions/topo50-trial.json` lists trial cells. `plan.py` writes each sheet as a source with one item, its GeoTIFF, plus its edition, footprint and claim (NZTM WKT). Per-cell `sourceIds` are the sheets whose claimed pixels reach an opaque z13 pixel.

### Rendering

Spec: min zoom 8, cell zoom 10, block zoom 12, max zoom 13.

- **z13 is the finest zoom.** The sheets are 4.2333 m per pixel (300 dpi at 1:50,000). z13 is 6.9–7.4 m per pixel at NZ latitudes; z14 would upsample everywhere.
- **Cells are z10** (about 30 km square on the ground at NZ latitudes). A full cell holds 85 tiles at z10–z13. The national plan has 547 cells, each meeting 1–6 sheets. A Topo50 offline area is then a few z10 cells of 8–16 MB each (trial below), and a cell takes about 10 s to build with 4 workers.
- **z8–z9 come from the overview** (`overview.py`, box averages of each cell's saved z10 composite). They are regional views, 14–28× coarser than the sheets: labels are illegible, but bush, farmland, water and ice stay visible, so the Topo50 basemap does not go blank one or two zoom steps out from a route. Coarser than z8, a 1:50,000 map is only texture, and the layer draws nothing. The overview costs little because each level has a quarter of the tiles of the one above.
- **Each sheet is warped on its own** into each z12 block's 1024 × 1024 z13 pixels; the sheets are not on one pixel grid, so there is no VRT mosaic. A sheet's window (block plus 16 source pixels) is read from the raster and padded with zeros outside it, so GDAL never normalises over a partial source area. Two float bands go through GDAL `average` (area-weighted) from NZTM to EPSG:3857: colour × claim mask, and the claim mask (pixel centre inside the claim). Colour is Σ premultiplied colour / Σ mask over the block's sheets: an area average of the claimed source pixels. Joins need no seam rule. Where two grids meet, the summed mask is not exactly 1 (0.72–1.16 in the synthetic test), which only reweights neighbouring source pixels.
- **Alpha** is exact and binary, from geometry: a z13 pixel is opaque only if its centre is inside the union of claims and the union's boundary does not touch it. `holesPx` counts opaque-eligible pixels no claimed source pixel reached (expected 0). RGB under alpha 0 is black.
- **Neat lines.** Each GeoTIFF draws its map frame along the footprint edge: a 1–2 pixel cyan line plus anti-aliasing. Left as it is, every join would show a 24 × 36 km grid of lines. `topo50_frame.py LOCK` measures how far the line reaches on each side of every sheet: rows whose median red, over the middle 60% of a side, is below 60% of the interior's. The deepest line pixel centre lies 4.23 m inside at the top and left, 8.2 m at the bottom and 9.7 m at the right, on all 445 sheets in the lock. `FRAME_M` places each side's cut midway to the first clean pixel: 6.35, 6.35, 10.3 and 11.8 m. Pixels inside those bands are replaced by the nearest clean pixel of the same sheet, by 4-neighbour propagation in a fixed order. Nothing under the line survives in either sheet. The replaced band is copied edge content, not data: about 18 m (2–3 z13 pixels) across a join. It is faint, and visible mostly where contours are dense, as a slight step in lines crossing the join.
- **Coarser zooms** are exact 2×2 box averages of the z13 floats (a parent is opaque only if all four children are): z12 in the block job, z11 and z10 in the parent.
- **Encoding** (user decision 2026-11-03, `topo50-2`; 4:4:4 in `topo50-1` was dropped because Android 16 decodes AVIF only as 4:2:0): AVIF quality 75 at every zoom, 4:2:0, AOM speed 8, 8-bit, full range, one thread, no autotiling. Fully opaque tiles are RGB with no alpha plane; only tiles at the union's edge carry a lossless alpha plane. Every tile is decoded back and its alpha compared.

### Trial (2026-11-03)

Three z10 cells built from the committed lock by `plan.py topo50-trial` and `worker.py run topo50-trial`, with `BUSHLINE_COVERAGE_DIR` set to a scratch directory. The worker ran with 4 processes under `nice -n 19 ionice -c3` while the production aerial build used 8 threads (load average 8.9–10.0). Opaque area is per-tile opaque pixels × ground pixel area at the block's centre latitude.

| Cell | Sheets | Tiles | Bytes | Opaque km² | KB/km² (z10–z13) | z13 KB/km² | z12 KB/km² | Wall s | Block-task Σ s |
|---|---|--:|--:|--:|--:|--:|--:|--:|--:|
| Wellington 1009/641 | BQ31, BQ32 | 85 (15 with alpha) | 7,776,563 | 775.0 | 10.03 | 6.94 | 2.33 | 8.2 | 26.2 |
| Aoraki / Mount Cook 995/650 | BX14, BX15, BY14, BY15 | 85 | 15,750,438 | 800.3 | 19.68 | 13.86 | 4.39 | 10.7 | 36.4 |
| Tongariro 1011/633 | BH34, BH35, BJ34, BJ35 | 85 | 10,381,492 | 918.9 | 11.30 | 7.33 | 2.89 | 10.4 | 33.8 |
| Total | 10 sheets | 255 | 33,908,493 | 2,494.3 | 13.59 | | | 29.4 | 96.4 |

- The worker run took 30.3 s wall, including the first SHA-256 check of the 10 seeded sheets.
- Every tile decodes as AV1 profile 1 with no chroma subsampling. `holesPx` was 0 in every cell.
- Rebuilding gave byte-identical cells: the same three objects were built under a provisional lock earlier.
- The trial z13 rates (built at 4:4:4, `topo50-1`) matched the codec comparison's AVIF q75 4:4:4 figures per sheet (BQ31 6.1, BX15 12.9, BH34 8.7 KB/km²). The cells mix several sheets, sea and land.
- The z8–z9 overview from these three cells has 6 tiles: 129,183 tile bytes in a 129,352-byte archive.
- `publish.py` assembled a scratch release, with `BUSHLINE_DATA_DIR` set to a scratch store. The server accepted the layer: AVIF, 512 px, z8–z13, cell zoom 10, overview z8–z9. Its layer JSON was 5,844 bytes with 10 sources. Substituting all 445 sheet sources gives **191,688 bytes**, 73% of the 256 KiB limit.

National figures, labelled as estimates:

- The plan has 547 cells. At about 10 s each with 4 workers, that is about 1.5 h of building.
- The claims cover 373,776 km² (NZTM, including sea inside sheets). At the trial's 10.0–19.7 KB/km², that would be 3.7–7.4 GB. The three trial cells are dense (city, alpine contours, forest and tracks), and sea and farmland should compress better, so the real total is likely nearer the low end. Not measured.

### Keys and acquisition

`topo50.build_key` hashes the spec and cell, `topo50.RENDER_VERSION`, the PMTiles writer, codec, GDAL and NumPy versions, the encoding (options, alpha, `FRAME_M`), tile size, and per sheet (sorted by code) its footprint, claim and SHA-256. It has its own render version and golden test (`test_topo50.py`: three synthetic sheets on different grids, one an extension). Aerial and satellite keys are unchanged: all 5,092 keys of the queued production plans are identical before and after this change.

The worker takes the lock's downloads from `~/.local/share/bushline/sources/topo50/` as seeds (SHA-256 checked once, never deleted). Otherwise it fetches whole files from `static.topo.linz.govt.nz` like other whole COGs: ranges pinned with If-Match, SHA-256 checked against the lock, at most 8 connections to that host.

### Publishing

When the queued plans include built Topo50 cells, `publish.py` builds the `topo50` layer from them instead of the Anchorage fixture. Attribution follows LINZ's wording for adapted LINZ-owned data: "Topo50 maps: contains data sourced from the LINZ Data Service (layer 50767 URL) licensed for reuse under CC BY 4.0 (licence URL); reprojected and re-encoded by Bushline." Each sheet that drew pixels is a source with its title, licensor (Toitū Te Whenua Land Information New Zealand), licence, edition, GeoTIFF URL, Last-Modified and SHA-256. A layer must come from one lock.
