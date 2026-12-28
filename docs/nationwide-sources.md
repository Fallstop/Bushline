# Nationwide maps from Bushline's own server

## Decision (2026-11-01)

The user replaced the earlier free-tier design (direct streaming from LINZ Basemaps and OpenFreeMap, plus a Cloudflare R2 store for small packs). Instead:

- **One self-hosted Docker server** with multi-terabyte storage serves every Bushline layer. The same tiles back live map browsing and offline downloads.
- **AVIF everywhere for raster layers.** Bushline keeps its own AVIF derivatives, not the source originals. This saves server disk, transfer time and phone storage. Imagery is AVIF graded by zoom: q35 at the finest 0.25 m level (`docs/abel-tasman-avif.md`), higher quality zoomed out (see Encoding rules). Topo is not a raster layer: it is drawn from vector packs (see Encoding rules).
- **One schema per layer**, built from bulk open-data sources. No third-party tile API, API key or per-provider style is part of the app.
- The earlier Cloudflare Worker and R2 backend was retired before it was deployed. Server hostnames, addresses and credentials stay out of this repository.

This architecture is in use: a development server serves national OSM, satellite and elevation layers, the national vector Topo packs, aerial imagery for part of NZ (growing), and the national DOC dataset; see [coverage-progress.md](coverage-progress.md). No production deployment exists yet.

## Why not provider streaming

The data licences (CC BY 4.0, ODbL) allow redistributing derived tiles. The hosted services that could stream them are the constraint:

- [LINZ Basemaps](https://basemaps.linz.govt.nz/docs/user-guide/technical-documentation/) needs a registered key. Its [terms](https://www.linz.govt.nz/guidance/data-service/linz-basemaps-guide/linz-basemaps-terms-use) allow "reasonable use" and restriction, and give no approved bulk offline-download pattern.
- [OpenFreeMap](https://openfreemap.org/tos/) limits offline downloads to 3,000 tiles / 50 MB, and its OpenMapTiles schema differs from the Protomaps v4 schema the app renders.
- The [OSMF tile policy](https://operations.osmfoundation.org/policies/tiles/) prohibits offline prefetching. Never use those servers.

Serving our own tiles gives identical online and offline rendering, one codec and schema per layer, no keys or rate limits, and one attribution model. The costs are the build pipeline, keeping layers current, and the server's uplink, availability and abuse protection.

## Bulk sources

| Layer | Source and access | Licence and attribution |
| --- | --- | --- |
| OSM vector | Dated [Protomaps build](https://maps.protomaps.com/builds/) extracted to NZ (`pmtiles extract`), or a Planetiler build from the [Geofabrik NZ PBF](https://download.geofabrik.de/australia-oceania/new-zealand.html) once hiking tags need control. Keep the Protomaps v4 schema. | ODbL. `© OpenStreetMap contributors`, licence link, offline notice; retain reproducible inputs. |
| Aerial and satellite imagery | Public `s3://nz-imagery` COGs ([registry](https://registry.opendata.aws/nz-imagery/), [STAC](https://nz-imagery.s3.ap-southeast-2.amazonaws.com/catalog.json)); intended for bulk access, no key. | CC BY 4.0, **licensor varies by survey**: copy STAC `providers` licensor roles, capture dates and true resolution into each layer. |
| Topo | NZ Topo50 vector data from LINZ's Kart repositories as GeoPackage (release 67), with LINZ's per-sheet relief shade; NZ Topo250 vector layers and relief from the LINZ Data Service (needs an LDS key). Drawn by `toporender` into one pack per scale; see [toporender/README.md](../toporender/README.md) and [TOPO250.md](../toporender/TOPO250.md) for provenance. The Chatham Islands are in Topo250 but not Topo50. | CC BY 4.0, Toitū Te Whenua LINZ. Whenever Topo is on, the app credits LINZ under the map; About gives the licence, says Bushline drew it from LINZ vector data and is not an official LINZ map, and gives each pack's build date. |
| Elevation | Public `s3://nz-elevation` 1 m bare-earth DEM COGs ([registry](https://registry.opendata.aws/nz-elevation/)). NZVD2016 heights; gaps remain gaps. | CC BY 4.0, per-survey licensor. |
| DOC tracks, huts and campsites | Public ArcGIS FeatureServers `DOC_Tracks_Open_Data`, `DOC_Huts_Open_Data` and `DOC_Campsites_Open_Data`, paginated into dated snapshots pinned in `tooling/maps/lock/doc-*.json` and published as a release dataset ([doc-national.md](doc-national.md)). | CC BY 4.0: the licence text names and links 4.0, and the old 3.0 badge beside it is treated as stale (gate resolved 2026-11-03). Credit the Crown copyright and DOC in writing (no emblem), with the snapshot date and an out-of-date note. |

Measured sizes (2026-11-01): the configured LINZ imagery source stack is at least 16.35 TB, including overlapping surveys; the 2025–2026 nationwide 10 m satellite layer is 6.80 GB; the NZ OSM PBF is 405.6 MB. The Abel Tasman test reduced 7.31 GB of covering source COGs to 120 MB of AVIF q35 tiles plus index for the 235.6 km² park. National AVIF size is **not measured**; build representative regions before committing to a national run.

## Encoding rules

- Never upsample. Each region keeps its true source resolution and capture date; coarser surveys stay coarse.
- Imagery: AVIF graded by zoom: q35 at z18 (0.25 m), q50 at z17, q65 at z16, q80 at z15 and coarser; AOM speed 8, 8-bit 4:2:0, lossless alpha. Measured on the Anchorage sample (6.46 km²): 824 KB/km², 1.68× all-q35, with roughly half the RGB error on zoomed-out levels. Quality per zoom is part of each cell's build key.
- Topo: no raster tiles. Each scale is one immutable pack of vector tiles (quantised, delta-coded and zstd-compressed; `toporender/blood/carto/pack`), about 1.5 GB for national Topo50 and 97 MB for Topo250. The app and the web read a pack a tile at a time by range request from `/topo/` on Bushline's server and draw it on the GPU. Packs are not part of the tile release.
- Retired raster Topo50 (user decision 2026-11-03, "for now"), kept for the record: AVIF quality 75 at every zoom, **4:2:0**, AOM speed 8, 8-bit, full range, one thread; opaque RGB, with lossless alpha only on tiles at the edge of the sheet union. z13 is the finest zoom, since the sheets are 4.2333 m per pixel and z14 would upsample. Coarser zooms are area averages (GDAL `average` from NZTM at z13, then 2×2 box averages).
  - History: on 2026-11-02 the user chose q75 4:4:4 after the comparison in `docs/topo50-codec.md`, where 4:2:0 visibly shifts thin coloured contours and roads.
  - A device check on the Android 16 emulator (branch `test/topo50-avif-444`) found that the platform AV1 decoder (`c2.android.av1-dav1d`) outputs only 4:2:0, so 4:4:4 tiles displayed with the same shifts while costing 40% more bytes.
  - Options not taken for now: lossless WebP (exact, about 2× the size), and decoding AVIF in the app (correct 4:4:4, but app work).
  - 4:2:0 AVIF is the same decode path as the device-validated aerial imagery.
- Elevation stays lossless numeric data (a grid for profiles, optionally lossless RGB-DEM tiles for hillshade), never lossy AVIF.
- Vector tiles stay MVT.
- The app targets Android 13+ (`minSdk` 33) and decodes AVIF itself with libavif and dav1d inside its MapLibre build, because Android 13's own decoders dropped alpha on the tested phone ([older-phone-performance.md](older-phone-performance.md)).

## Integration checks

- Every layer carries attribution, coverage, source dates and resolution.
- Cache and download keys include layer, revision, coordinates and encoding.
- Downloads show estimated size, enforce actual byte limits, honour HTTP 429/backoff and resume safely.
- Airplane-mode tests must prove tiles, styles, fonts, sprites and attribution are local before reporting an area ready.
- 3D terrain needs elevation data and verified datum handling; imagery alone does not supply it.
