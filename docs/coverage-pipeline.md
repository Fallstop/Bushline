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
- `BUSHLINE_COVERAGE_SEEDS`

The worker pauses itself when `/home` free space drops below the minimum, and stops prefetching when scratch exceeds its budget.

A cell is done only after its archive is fsynced, renamed to its SHA-256 name and its row committed to `STATE/state.db` (WAL, `synchronous=FULL`). A crash or stop loses at most the cell in progress. Partial downloads resume from their chunk maps. Failures are logged in the `failures` table and retried on the next start.

## Publishing

`publish.py RELEASE --retain PREVIOUS` writes a cells manifest and aerial layer config from `state.db`. The config carries per-survey sources with licensors, producers, NZ-local capture dates, true resolution and the pinned collection hash. It then runs `bushline-tiles assemble` with the OSM and Topo50 configs. Per-cell `sourceIds` are the surveys that drew at least one pixel in that cell.

Attribution follows LINZ's rule for imagery it hosts but does not own (verified 2026-11-02):

- Each source carries `"Sourced from the LINZ Data Service [(layer URL)] and licensed by <licensors> for reuse under CC BY 4.0"`, plus a link to LINZ's attribution guide.
- The layer string names licensors only and states that Bushline modified the data. Producers and LINZ are not copyright holders.
- Satellite adds "© Planet" and the Copernicus Sentinel modified-data notice. A release publishes exactly the build keys of the queued plans (`STATE/control/queue`; a later plan wins for a shared coordinate). Each planned cell's current key is looked up in `state.db`; cells not yet built under that key are left out, and so are empty ones (for example, after a re-lock removes a cell's only survey). Nothing resurfaces from older builds. Keep a plan queued for as long as its cells belong in releases.

`assemble` accepts `"cells": "<manifest>"` instead of `"input"`. It validates every tile against its cell and the layer's source IDs, then reuses the canonical object writer. `bushline-tiles gc [--delete]` removes objects no current or retained release references, and refuses within 10 minutes of a pointer change.

Before publishing, verify that the app parses the release (shared tileapi tests or a cross-check against real server output). Publication remains a manual step.
