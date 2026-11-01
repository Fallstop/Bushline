# Nationwide maps from Bushline's own server

## Decision (2026-11-01)

The user replaced the earlier free-tier design (direct streaming from LINZ Basemaps and OpenFreeMap, plus a Cloudflare R2 store for small packs). Instead:

- **One self-hosted Docker server** with multi-terabyte storage serves every Bushline layer. The same tiles back live map browsing and offline downloads.
- **AVIF everywhere for raster layers.** Bushline keeps its own AVIF derivatives, not the source originals. This saves server disk, transfer time and phone storage. Imagery is AVIF graded by zoom: q35 at the finest 0.25 m level (`docs/abel-tasman-avif.md`), higher quality zoomed out (see Encoding rules). The user proposed quality 75 for Topo50, still to be checked for label and line legibility (see below).
- **One schema per layer**, built from bulk open-data sources. No third-party tile API, API key or per-provider style is part of the app.
- The Cloudflare backend is retired; see `docs/backend.md`. Server hostnames, addresses and credentials stay out of this repository.

This is the intended architecture. No national build, server or deployment exists yet.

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
| Topo50 | Public per-sheet GeoTIFFs from `static.topo.linz.govt.nz` ([layer 50767](https://data.linz.govt.nz/layer/50767-nz-topo50-maps/)), no key. | CC BY 4.0, `Sourced from the LINZ Data Service…`; keep sheet editions. |
| Elevation | Public `s3://nz-elevation` 1 m bare-earth DEM COGs ([registry](https://registry.opendata.aws/nz-elevation/)). NZVD2016 heights; gaps remain gaps. | CC BY 4.0, per-survey licensor. |
| DOC tracks and huts | Public ArcGIS FeatureServers `DOC_Tracks_Open_Data` and `DOC_Huts_Open_Data`, paginated into dated snapshots. | CC BY 4.0 text (the item still shows an old 3.0 badge: release gate). |

Measured sizes (`docs/nas-hosting-assessment.md`): the configured LINZ imagery source stack is at least 16.35 TB, including overlapping surveys; the 2025–2026 nationwide 10 m satellite layer is 6.80 GB; the NZ OSM PBF is 405.6 MB. The Abel Tasman test reduced 7.31 GB of covering source COGs to 120 MB of AVIF q35 tiles plus index for the 235.6 km² park. National AVIF size is **not measured**; build representative regions before committing to a national run.

## Encoding rules

- Never upsample. Each region keeps its true source resolution and capture date; coarser surveys stay coarse.
- Imagery: AVIF graded by zoom: q35 at z18 (0.25 m), q50 at z17, q65 at z16, q80 at z15 and coarser; AOM speed 8, 8-bit 4:2:0, lossless alpha. Measured on the Anchorage sample (6.46 km²): 824 KB/km², 1.68× all-q35, with roughly half the RGB error on zoomed-out levels. Quality per zoom is part of each cell's build key.
- Topo50: the user's proposed AVIF q75 is untested. Thin coloured contours and small labels are where 4:2:0 chroma and lossy coding fail first. Compare q75 at 4:4:4 with lossless WebP on dense sheets before adopting it.
- Elevation stays lossless numeric data (a grid for profiles, optionally lossless RGB-DEM tiles for hillshade), never lossy AVIF.
- Vector tiles stay MVT.
- The app targets Android 16+ (`minSdk` 36), where the platform decodes AVIF. The pinned MapLibre renderer's AVIF path, exact alpha and decode cost still need the device tests in `docs/native-section3-plan.md`.

## Integration checks

- Every layer carries attribution, coverage, source dates and resolution.
- Cache and download keys include layer, revision, coordinates and encoding.
- Downloads show estimated size, enforce actual byte limits, honour HTTP 429/backoff and resume safely.
- Airplane-mode tests must prove tiles, styles, fonts, sprites and attribution are local before reporting an area ready.
- 3D terrain needs elevation data and verified datum handling; imagery alone does not supply it.
