# Bounded Anchorage terrain and aerial imagery fixture

Built 2026-11-01. Entry point: [`data/anchorage-terrain/manifest.json`](../data/anchorage-terrain/manifest.json), revision `anchorage-terrain-2026.11.01.1`. Independent of the existing six-object Anchorage manifest and release. **integrationReady: false**. No application, renderer, UI, build, device, credential, cloud, Git commit or release changes were made.

This is real source data for bounded engineering tests, not a complete route or navigation product. Requested bounds are `[173, -41.02, 173.10, -40.92]`. Three DEM tiles and fourteen aerial tiles intersect that box. Acquisition does not imply complete rectangular coverage: the DEM survey ends before the eastern edge and contains substantial coastal/missing areas. Missing elevation is never replaced by sea level.

## Delivered objects

The manifest gives repository-relative immutable object paths, exact SHA-256, encoded byte length, encoding and dimensions. All generated binaries are local under ignored `data/anchorage-terrain/objects/`; no artifact was published. The default deliverable is **6,824,841 bytes (6.51 MiB)** including original documentary evidence:

| Default component | Exact bytes |
| --- | ---: |
| NZVD2016 501×501 signed-int16 decimetre heights, gzip | 65,688 |
| Corresponding validity bitset, gzip | 406 |
| Aerial imagery PNG RGBA PMTiles v3, z11–14 | 3,059,148 |
| Geographic terrain-masked 1024×1024 PNG drape | 635,684 |
| Original source metadata, report, licence and evidence tar.gz | 3,063,915 |

The optional **NZGD2000 ellipsoidal candidate** is 66,384 height bytes plus the same 406-byte mask. It is explicitly **not WGS84**, is excluded from defaults and is not accepted as ready for the existing WGS84-only WorldWind seam. Keep profile heights in NZVD2016.

The evidence archive includes the original survey PDF, distributor HTML, collection/selected and discovery item records, capture-area metadata, geoid source README, licence text and LINZ copyright page. Full SID ZIPs and GTX remain in ignored acquisition storage, pinned by checksum in `provenance/inputs.lock.json`. Preserve the raw cache for exact historical rebuilding. The small manifest, provenance, tooling and this document are ready for review; generated caches, large binaries and Python bytecode are ignored within the owned directories only.

## Source, rights and datum evidence

- [LINZ DEM collection](https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json), ID `01HQMDGG25AWBPBT4F3T2NFRZH`: CC BY 4.0, Tasman District Council licensor, Aerial Surveys producer, Toitū Te Whenua LINZ host/processor. NZ capture dates **7–17 August 2023**. Selected DEM IDs: `BP25_10000_0204`, `BP25_10000_0303`, `BP25_10000_0304`.
- [OpenTopography record](https://portal.opentopography.org/datasetMetadata?otCollectionID=OT.012024.2193.1) explicitly declares NZVD2016 / EPSG:7839 and links LINZ DEM layer 115728. The [original survey report](https://object.cloud.sdsc.edu/v1/AUTH_opentopography/www/metadata/NZ23_AbelTas_GB_metadata.pdf), printed page 3 / PDF index 2, establishes NZTM2000 horizontal and NZVD2016 vertical for its products including the 1 m DEM, converted from NZGD2000 ellipsoidal heights using NZGeoid16. Its older footer template is retained; matching title/capture dates/distributor linkage establish relevance.
- [Aerial collection](https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/collection.json), ID `01JXXM4JBZGGRP69V3NF63NCRZ`: same licensor/producer/host, CC BY 4.0. All selected item metadata retain the UTC capture interval `2024-12-05T11:00Z`–`2025-03-26T11:00Z`, corresponding to NZ **6 December 2024–27 March 2025**. Label this **aerial imagery**, not satellite imagery or current conditions. Selected IDs are listed in `provenance/selection.json`; they are BP25 5000 rows 03–05 columns 05–08, and row 06 columns 05–06.
- [LINZ geoid source page](https://www.linz.govt.nz/products-services/geodetic/geodetic-software-and-downloads/geoid-transformation-grids) identifies authoritative SID. [LINZ copyright terms](https://www.linz.govt.nz/copyright) license LINZ-produced content under CC BY 4.0 unless stated otherwise. Attribution: “This work is based on/includes Toitū Te Whenua Land Information New Zealand data licensed for reuse under CC BY 4.0.” No logos are used. Alternative GTX is explicitly unsupported by LINZ and was used only for a numerical cross-check.

Offline attribution must accompany installation: **© Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ, CC BY 4.0**. Retain source links, dates and the modifications notice in the manifest. Source collection licences authorize adaptation and redistribution with attribution; this task performs no public publication.

## Numeric height contract

The canonical profile grid is geographic **EPSG:4167 (NZGD2000)** horizontally and **EPSG:7839 (NZVD2016)** vertically. Do not infer a vertical datum from source EPSG:2193 alone. Horizontal degree values use longitude then latitude. The box's numeric coordinates are carried into NZGD2000; they are not epoch-resolved WGS84 survey coordinates.

- Posts include the four bounds: `lon = west + column × (east-west)/(width-1)`, `lat = south + row × (north-south)/(heightRows-1)`.
- Row 0 is **south**, final row north; columns west to east. Row-major samples. The default has 251,001 posts, with steps 0.0002° (about 16.8 m east–west and 22.2 m north–south at this latitude).
- Height stream: standard gzip, deterministic mtime 0, little-endian signed int16; multiply each decoded integer by 0.1 to get metres. Exactly **502,002 decoded height bytes**. No header is hidden in the stream; the manifest owns dimensions, type and scale.
- Validity: separate gzip, **31,376 decoded bytes**, packed least-significant-bit first, index `row*width+column`; trailing unused bits zero. **99,828 valid posts (39.77%)**. A zero bit means missing, regardless of stored height. Missing heights are stored numerically as zero solely for compression. Valid zero and negative source heights remain legitimate.
- Every output height is the native 1 m DEM pixel containing the transformed post, sampled without smoothing. Its source pixel centre is at most about 0.707 m away in NZTM. Zero *processing* error at a post means copied pixel values, not an exact physical terrain height at that geographic coordinate.
- Validity is deliberately conservative. A native nodata integral image rejects a post if its surrounding square (radius **34 source metres** at the default resolution) includes missing data or falls outside the acquired mosaic. This exceeds the grid-cell diagonal here, so bilinear interpolation cannot bridge source holes. It removes some genuinely valid coast/edge posts: 102,597 source-valid posts become 99,828 supported posts. Nothing is filled or expanded.
- The reference decoder rejects outside coordinates, non-finite inputs and interpolation when any positive-weight corner is invalid. Zero-weight missing neighbours do not invalidate an exact post. No native GDAL dependency is needed: [`decoder.py`](../tooling/terrain/decoder.py) uses Python's standard library only and maps directly to ordinary integer/gzip/bitset decoding.

The mask is coverage authority, not the rectangle or simplified STAC capture polygon. Geometry can still appear at zero in WorldWind's mesh holes; native picking must reject it. The drape is masked to all four enclosing valid default posts, which is more conservative than exact-post sampling.

## Conversion and remaining renderer gate

The LINZ SID repository is pinned to commit `d2819dcd09d5d556c74d098ba932fd3893372cf6`. The extracted authoritative SID member SHA-256 is `c642bfd1b9f1bfaa417840ae28a9c6a4ae057033bc54469c89bd81c820a8499d`. Its bytes match the separately downloaded official LINZ SID member exactly.

`geoid.py` parses the authoritative 2101×1801 one-arcminute SID and bilinearly interpolates separation **N**. The sign is **h(NZGD2000 ellipsoidal) = H(NZVD2016) + N**. Default valid-post separations range from **16.9571663232 to 17.5622190560 m**. The candidate is quantized only after adding separation to unquantized source heights. Its mask is identical to the profile mask.

All sixteen supplied `Test points.xlsx` NZGD2000→NZVD2016 controls are parsed and checked. Fifteen agree within 0.5 mm. **A2LD differs by 2.985519 mm**; this discrepancy is preserved, not corrected or described as millimetre agreement. The 3.1 mm regression threshold accommodates the observed exception; it is not a geoid accuracy estimate. Every SID grid value also matches the unsupported alternate GTX to within **0.000001905 m** (float representation difference). Neither comparison establishes physical datum accuracy.

**Gate:** no specific WGS84 realisation/epoch transformation or defensible bound for a NZGD2000→WGS84 approximation was established. The candidate is therefore labelled NZGD2000 ellipsoidal and `rendererReady:false`. Native owners must establish that transformation or explicitly document and accept a bounded display approximation before adapting it to the WGS84-only seam. No silent relabelling is allowed. The MapLibre reprojection uses GDAL/PROJ's ordinary NZGD2000-to-WGS84 display alignment; it is an unquantified frame approximation, not an epoch-aware survey transform. The geographic drape retains EPSG:4167.

WorldWind must keep **NoGeoid**, with default EGM96 excluded. Applying either EGM96 or NZGeoid again to the candidate would be wrong. Original NZVD2016 profiles must not round-trip through renderer heights.

## Measured size and approximation

`provenance/resolution-measurements.json` compares bilinear unquantized grids with native 1 m pixel values at a separate **1000×1000 geographic reference lattice**, deliberately not the tested post lattices. Comparisons include only reference-valid points with fully supported interpolation. Sample populations vary slightly because coarser validity erosion removes more boundary area. These are processing/discretization measurements, not survey accuracy or device measurements.

| Posts | Approximate N–S spacing | int16 dm height + mask bytes | Compared points | RMS / p95 absolute / max absolute error, m |
| --- | ---: | ---: | ---: | --- |
| 251² | 44.5 m | 17,297 | 382,864 | 2.098 / 5.090 / 26.572 |
| **501² default** | **22.2 m** | **66,094** | **395,840** | **0.966 / 2.246 / 22.078** |
| 1001² | 11.1 m | 249,906 | 403,184 | 0.472 / 1.017 / 11.547 |

Default encoding variants: int16 decimetres **66,094 bytes**, int32 centimetres **107,112 bytes**, float32 **159,481 bytes**, including the common 406-byte compressed mask. Quantization is measured separately: decimetres max **0.050 m**, RMS **0.036922 m**; centimetres max **0.005 m**, RMS **0.002439 m**; float32 reproduces copied source floats exactly. The 501² decimetre default is a compact test product; it is not a guarantee of sub-metre profile accuracy, especially on steep terrain. The 1001² alternative remains available for profile-detail comparisons.

The survey report printed page 2 reports **0.181 m RMS and standard deviation** for ground-classified LiDAR TIN against open-land control points, mean difference 0.00 m. That statistic does not apply automatically to every DEM pixel, vegetation class, coastal edge or derived grid. It is distinct from the measured approximation and quantization errors above; no combined physical error estimate is invented.

Imagery uses source **4 m overviews** (factor 16 from 0.25 m). Nearest sampling preserves their pixels and alpha; partially transparent overview pixels are rejected. This mask is at overview resolution, not a claim of exact 0.25 m coastline coverage. Web Mercator output uses PNG RGBA, tile size 256, z11–14; the optional z11–13 archive is **876,442 bytes** versus **3,059,148 bytes** at z14. Every zoom's padded tile pixels are explicitly alpha-clipped by pixel centre to the exact requested bounds. Transparent pixels remain transparent, not black terrain. The PMTiles archive embeds attribution; MapLibre Native still needs its local raster source/layer integration checked.

Both geographic drapes have pixel-centre samples, **north-to-south rows**, outer pixel edges at the exact bounds, RGBA PNG and EPSG:4167. Default 1024²: **635,684 bytes**, **405,574 visible pixels**. Alternative 2048²: **2,095,381 bytes**, **1,619,690 visible pixels**. Before the terrain mask, nearest-expanded 1024 imagery versus 2048 imagery has RGB RMS **8.669** and mean absolute **4.293** on the 0–255 scale over 3,377,374 common valid pixels. This is a numerical downsampling comparison, not a perceptual rating. No extra detail is implied by overzooming.

## Acquisition, accounting and immutable identity

Measured HTTP response-body bytes, including metadata and geoid cross-checks: **73,373,373**. Charged conservative total: **76,256,957 bytes (72.72 MiB)** across **176 requests**, against **524,288,000 bytes / 500 MiB**. New dependency downloads: **0**. The pinned existing Python/maps environment, PMTiles executable and Docker image were reused read-only. No public OSM tile server was accessed.

`provenance/transfers.json` records each request, observed body length, response-header byte count and completion state. Before any request, the code persists a reservation for its full permitted body plus 16 KiB overhead. Completed requests charge actual entity bytes plus that overhead; interrupted/failed requests retain their full reservation. No automatic retry exists; an explicit retry would be charged again. This is measured application-layer traffic with a conservative overhead allowance, **not packet-captured TCP/TLS accounting**.

The gateway permits only explicit bounded ranges, verifies HTTP 206 and exact Content-Range/total length, and sends `If-Match` against a pinned strong ETag for every subsequent range. STAC's advertised whole-COG SHA-256 is retained but **not claimed verified**, since entire COGs were not downloaded. Every acquired range has its own verified SHA-256. Collection metadata pins item hashes; `inputs.lock.json` pins all selected metadata, documentary originals and range bytes. A source revision fails checksum/validator checks rather than mixing versions.

Cached files require a well-formed matching receipt, URL/range, byte count, SHA-256, status, timestamp and headers. A missing receipt or corrupted cache fails closed; no automatic repair hides provenance loss. For deliberate recovery, remove only the affected file and receipt and use `--acquire`; preserve the cumulative transfer ledger. Downloaded binaries/raw data stay ignored. Use a new revision if source identities change.

## Reproduce and verify

Requirements: existing `tooling/maps/.venv` with Python **3.12.14**, pinned package versions and the existing PMTiles binary, `uv`, and locally installed GDAL image `ghcr.io/osgeo/gdal@sha256:dab1ba40a7e1bae196db8ce29263f53478f24068eb07e6bb8ac3b2b8000dd9d0`. `toolchain.py` checks the maps lock hash, tool hash and versions; it never installs anything. All Python invocations use `uv --offline --no-sync`, Python downloads disabled. Local GDAL containers use `--pull=never --network=none`.

```sh
cd $HOME/Documents/projects/Bushline

# Regenerate crops, all variants, drapes, PMTiles and manifest from retained ranges;
# acquisition is cache-only, and the test suite runs at the end.
./tooling/terrain/run.sh

# Restore missing pinned inputs, if necessary, under the existing cumulative cap.
# It still rejects corrupt files/receipts and changed upstream identities.
./tooling/terrain/run.sh --acquire

# Explicit byte-identical offline rebuild audit and validation receipt.
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/terrain/rebuild_check.py

# Tests only, no input downloads.
TERRAIN_OFFLINE=1 UV_PYTHON_DOWNLOADS=never \
  uv run --offline --no-sync --project tooling/maps \
  python -m unittest discover -s tooling/terrain -v
```

The maintained pipeline is not a `/tmp` recipe: all code, pins, receipts, immutable outputs and build intermediates have explicit repository paths. Discovery helpers preserve how selection was made; ordinary builds restore only locked identities, never live “latest”. A fresh input restoration retains original source content identity but records new acquisition receipts and adds to the historical ledger; compare artifact hashes, not newly acquired timestamps.

Seven test groups cover all artifact checksums/lengths and decoders; source sample/row/coordinate edges and holes; geoid sign/controls/frame gate; receipt integrity and byte accounting; missing/malformed/changed cache rejection; every PNG in both PMTiles variants including exact geographic clipping and drape alpha; corruption/path traversal rejection. `rebuild_check.py` regenerates all products from cached ranges and compares artifact, crop, manifest and provenance hashes plus the unchanged transfer ledger. Its result is retained in `provenance/validation.json`. Original non-deterministic CLI timing output is kept only in ignored work logs.

No device, Gradle, native rendering, profile UX, visual appearance, mesh picking, frame time, memory, energy or performance claim has been tested here. Native integration must validate frame handling, mask/row/coordinate decoding, local PMTiles support, drape alignment, cold offline launch and coastal hole behaviour before changing `integrationReady`. No subagents or sloop were run, per this task's explicit instruction.
