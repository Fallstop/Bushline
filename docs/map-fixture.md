# Anchorage offline integration fixture

Built on 2026-11-01 NZ time (acquisition timestamps are UTC). **Partial integration coverage**, bbox `[173.00, -41.02, 173.10, -40.92]`; this is **not the complete Abel Tasman Coast Track**, a navigable itinerary, or proof of current access.

The machine-readable entrypoint is [`data/anchorage/manifest.json`](../data/anchorage/manifest.json). Paths in that file resolve from the repository root. All six components are separate immutable SHA-256 objects under `data/anchorage/objects/`. There are no hosted URLs and no ZIP/unpacking step. Generated objects, raw sources and intermediates are gitignored pending the parent's artifact-delivery decision; the manifest, provenance, tooling and dependency lock are intended for review/commit later.

## Measured delivery size

| Component | Exact bytes | Content |
| --- | ---: | --- |
| Vector | 825,559 | PMTiles v3, gzip MVT, z0–14, 72 addressed tiles |
| Topo | 7,664,560 | PMTiles v3, PNG RGBA, z11–15, 183 addressed tiles |
| DOC tracks | 129,635 | 23 independent, clipped source assets |
| DOC huts | 3,869 | Anchorage Hut and Holyoakes Shelter |
| Source provenance | 41,535 | Original upstream metadata, dates, licence conditions and processing |
| Attribution/licences | 71,523 | Offline credit and original CC BY 4.0 / ODbL texts |
| **Total** | **8,736,681** | **8.33 MiB**, excluding implementation-owned styles/glyphs/sprites |

SHA-256 values and exact local paths are authoritative in the manifest. Build storage is larger: it includes the original 144,699,048-byte GeoTIFF, downloaded tool archive/ranges, MBTiles intermediate and Python environment. Do not copy `raw/` or `work/` onto the phone. Install only the referenced objects. No performance, battery, APK size, or native-rendering result is claimed.

The acquisition ledger reserves **294,923,305 bytes (281.26 MiB)**, below the 500 MiB ceiling. This is a conservative upper bound including 65 MiB for locked wheels, the inspected 40,165,316 bytes of compressed GDAL layers plus metadata, and an 8 MiB discovery/header allowance; it is not a packet-level traffic measurement. Dataset fetches reserve their bounded length before transfer and charge failed attempts too. Range-only extraction rejects unrestricted upstream requests. No public OSM raster/vector tile API was used; no planet file was downloaded. z15 vector comparison was intentionally omitted.

## Reproduce

The verified objects are also preserved in the private GitHub prerelease [data-anchorage-2026.11.01.1](https://github.com/Fallstop/Bushline/releases/tag/data-anchorage-2026.11.01.1). From an authenticated checkout, restore the six hash-named objects without rerunning acquisition:

```bash
gh release download data-anchorage-2026.11.01.1 --repo Fallstop/Bushline \
  --dir data/anchorage/objects --pattern '[0-9a-f]*.*' --skip-existing
```

Verify restored files against the committed manifest before use; skipping an existing file is not validation. This is a development artifact source requiring repository access, not the production app's public map-download endpoint. Native builds should pin the release and validate each hash; runtime maps will use the separate hosting service.

Requirements: Linux x86_64, an existing Python 3.12 installation discoverable by `uv`, `uv`, Docker daemon access, and internet for uncached inputs. Python downloads are disabled to avoid an unbudgeted runtime download. No global Python/GDAL installation is needed.

```bash
cd /home/fallstop/Documents/projects/Bushline
./tooling/maps/run.sh

# Validation alone; no network needed after the build:
uv run --project tooling/maps --locked python -m unittest discover -s tooling/maps -v
```

`run.sh` performs bounded preparation, `uv sync --locked`, checksum-verified PMTiles bootstrap, official vector extraction, GDAL crop/warp/tiling, DOC ingestion, manifest generation, then tests. Scripts resolve paths relative to themselves. Existing source downloads are verified against their receipts and reused. The active cumulative transfer budget lives in ignored `work/transfer-budget.json`; its reviewable snapshot is in `provenance/transfer-budget.json`. It is never reset by the pipeline.

If acquisition is interrupted between publishing a file and its receipt, reuse fails with an explicit incomplete-cache error. Remove that file and its receipt, then rerun acquisition; the replacement transfer still counts against the existing budget. A pinned checksum does not replace the receipt's acquisition provenance. Malformed receipts and changed cached bytes also fail rather than being silently accepted.

Pinned toolchain:

- Official `protomaps/go-pmtiles` **v1.31.2**, Linux x86_64 release asset. Archive SHA-256 `3ed7dbf4ec2e6dfe5e25b6f70d1ffc932729f93c86db353bf514dd71010a312f`, cross-checked against the official GitHub release asset digest before extraction. Executable hash/version and original release LICENSE are retained in provenance.
- Official GDAL **3.13.3** image, selected from its OCI index after inspecting compressed layer lengths: `ghcr.io/osgeo/gdal@sha256:dab1ba40a7e1bae196db8ce29263f53478f24068eb07e6bb8ac3b2b8000dd9d0`. Container processing has networking disabled and uses the caller's UID/GID.
- Python **3.12.14**, `uv` **0.12.23** for this build. Rasterio 1.4.3, Shapely 2.1.2, Pillow 12.0.0 and pmtiles 3.7.0; all transitive versions, wheel sizes and hashes are in `tooling/maps/uv.lock`. Rasterio reads the alpha mask for validation; the pinned container performs raster production. NumPy 2.5.4 emits a rasterio deprecation warning during the alpha read; it did not affect the validated output.

Reproducibility has two meanings here: rebuilding the two archives from the retained source TIFF/range cache produced **byte-identical hashes**; re-querying live DOC services later creates a new dated snapshot. Retain the ignored raw snapshots alongside final objects if byte-identical historical DOC rebuilding is required. `provenance/inventory.json` records their bytes and hashes. Do not silently overwrite a published revision when refreshing.

Protomaps daily build retention is finite. If this build disappears, retained range inputs can rebuild it; otherwise explicitly choose a new dated build, update the pinned source/size/version and publish a new fixture revision. The pipeline does not silently switch to latest. Ordinary cached reruns do not refresh DOC; a deliberate future refresh needs fresh raw inputs and a new revision.

## Sources and transformations

### Protomaps / OpenStreetMap

The [official catalogue](https://maps.protomaps.com/builds/) uses `https://build-metadata.protomaps.dev/builds.json`. The retained catalogue selected `https://build.protomaps.com/20261031.pmtiles`, schema **4.15.2**, OSM replication time **2026-10-31T04:00:00Z**. Its advertised whole-planet length is 139,220,727,668 bytes. Its catalogue BLAKE3 is preserved, **not claimed verified**: only bounded ranges were acquired.

`vector.py` runs the official CLI through a loopback range gateway to cache ranges, enforce the cumulative cap, check exact 206 Content-Range/total length and consistent source validators. It performs `--dry-run` before extraction, with the effective command:

```bash
pmtiles extract SOURCE anchorage.pmtiles \
  --bbox=173.00,-41.02,173.10,-40.92 --maxzoom=14 \
  --download-threads=1 --overfetch=0
pmtiles verify anchorage.pmtiles
```

`SOURCE` in the actual script is the local bounded gateway for the pinned official upstream, not a substitute dataset. Saved logs contain the range estimates and extraction results. Each expected intersecting tile at every z0–14 is present. Extraction retains whole tiles, so low-zoom content extends outside the rectangle; the manifest only promises the selected bbox. Tile presence does not establish completeness of real-world hiking features. Upstream vector layer metadata may still say maxzoom 15; the archive header and manifest correctly cap the fixture at 14.

Offline credit: **© OpenStreetMap contributors** with the copyright/ODbL link; Protomaps identifies the basemap as an ODbL Produced Work. Natural Earth is also identified by upstream metadata and is public domain; its exact source version/date is unknown and recorded as such. Original archive metadata is retained, not stripped.

### LINZ BP25 Topo50

[Official BP25 Motueka page](https://www.linz.govt.nz/products-services/maps/new-zealand-topographic-maps/topo50-map-chooser/topo50-map-bp25-motueka) supplies the public GeoTIFF `BP25_GeoTifv1-05.tif`. HEAD gave 144,699,048 bytes before download. SHA-256 is `e913e4275071e7e7a79ff10ddf6c3922391cfb1d458dfb68abe10b09ec4db7bb`, also matching the source's multihash header. HTTP last-modified **2024-09-18T00:37:05Z** is recorded as a file timestamp, not a survey date. Edition: **v1-05**.

`topo.py` uses `gdalwarp` with explicit EPSG:2193 source CRS (the older TIFF has an unnamed NZGD2000 datum), EPSG:3857 destination, the requested geographic extent and rectangular cutline, destination alpha, bilinear resampling and z15 resolution `4.777314267823516` projected metres/pixel. It writes PNG MBTiles, runs average overviews with factors 2/4/8/16/32, then official `pmtiles convert`. GDAL omitted factor 32 for this small crop; actual delivery is **z11–15**, not z10. No additional map detail is implied by overzooming.

Coverage comes from the maxzoom alpha mask, intersected with the requested area. There are 7,190,210 valid pixels out of 7,190,380 crop pixels. Each PNG's alpha remains authoritative; lower-zoom resampling can extend a boundary by up to one pixel, so use manifest coverage for the supported area. White map pixels were not treated as nodata. Geographic bounds alone are not used as proof of valid raster coverage.

The CLI conversion emitted an invalid centre longitude; the script explicitly repairs the PMTiles centre to `[173.05,-40.97,13]`. Tests enforce that both archive centres lie inside the fixture. This alters header metadata only.

Credit: **Sourced from the LINZ Data Service; licensed by Toitū Te Whenua Land Information New Zealand for reuse under CC BY 4.0**. Include the source/licence links and the crop/reprojection/resampling modification notice. The original source sheet page and source raster metadata are retained; the source-sheet link provides edition/legend context. No imagery or DEM is included.

### DOC assets

Current public `DOC_Tracks_Open_Data/FeatureServer/0` and `DOC_Huts_Open_Data/FeatureServer/0` services were queried with the bbox in EPSG:4326. Layer/item metadata, count, ID set, and every raw page are retained. Chunk size is `min(50, maxRecordCount)`; both layers advertise 2000, and each bounded query fit one page. Returned OBJECTIDs must exactly match each requested chunk and the initial count. IDs and layer data-edit metadata are checked again after the query. Transfer-limit responses, changed snapshots, missing IDs and identity collisions fail the build.

`doc:<FlocID>` is the candidate stable ID; GlobalID is retained and checked for uniqueness. OBJECTID is only a snapshot/page reconciliation key. Source properties remain intact. `CharNameN` values become characteristic names, with arrays preserving repeated names and null values. No assumption is made that a characteristic occupies a particular column number. Raw accuracy, geometry-source and GIS-status codes/text remain available. Track records include default-generated geometry / “To be Actioned” flags; do not present these as surveyed geometry.

Each geometry is clipped independently to the bbox. No lines are joined, snapped or gap-filled. There are **23 track assets**, not 23 curated hikes; the POIs are **Anchorage Hut** (`ABTASCOT-HS04-HT04`) and **Holyoakes Shelter**. A source segment may extend beyond the fixture; `clipped` exposes that fact. The layer's data-edit time is not a recent inspection or access-status guarantee.

Credit: **© Crown copyright, Department of Conservation (NZ), CC BY 4.0**, acquisition dates and modification notice. Original item records explicitly name/link 4.0 but embed an old 3.0 badge; both are preserved, with reconciliation before public release recorded as outstanding. No logos or photographs were downloaded; photo URLs, if present in original properties, are not redistribution approval.

## Manifest v1 and native handoff

`manifestVersion: 1` defines a local fixture contract, not a hosted download API. `components[]` gives each component's ID, format/codec/schema, exact bytes, SHA-256 and repository-relative immutable `localPath`. Tile components add zoom range, archive bounds, inventory and valid-coverage information. GeoJSON components describe only their individual feature geometries. `sources[]` records provenance/licensing and date semantics; `dependencies`, `missingCoverage` and `readiness` prevent a false ready state.

The data is ready for native integration, but `integrationReady` is deliberately **false** until the native owner supplies and validates the local style/glyph/sprite dependencies. This fixture does no UI or style design. Use a matching **Protomaps v4** style for schema 4.15.2 and these source layers:

`boundaries`, `buildings`, `earth`, `landcover`, `landuse`, `places`, `pois`, `roads`, `water`.

Do not feed these tiles to an OpenMapTiles source-layer style. The native owner must pin the compatible style generation, local font/glyph ranges (including Māori macrons), sprite JSON/PNG and their licences/hashes; list only dependencies actually used. PMTiles does not bundle any of these. Topo uses a separate raster source with tile size 256, z11–15. Vector MVT extent is not a raster tile-size setting; `tileSize` is null for that component.

Copy chosen objects into Android private durable storage and use the installed absolute path, e.g. `pmtiles://file:///…/<sha256>.pmtiles`. The manifest's local path is not directly an Android URL. MapLibre Native documents PMTiles since 11.7.0; test the implementation's actual pinned SDK. No app/shared module was changed. The required next native gate is cold launch with networking disabled, all supported zooms/edges exercised, and zero HTTP attempts, followed by installer corruption/interruption/missing-dependency tests.

## Verification and remaining work

Six automated tests pass: component size/hash/path validation (including rejection cases), official archive verification/header/index checks, every PNG decoded/every MVT gzip payload decompressed, full expected vector tile inventory, raster coverage/transparency, DOC counts/identities/characteristics/raw quality/bounds, and missing-coverage/readiness assertions. Both archives were regenerated from cached source inputs and byte-compared successfully; `provenance/validation.json` records this. Tests validate data integrity, not visual legibility or native rendering.

Self-review finding ledger: corrected Topo centre metadata; corrected advertised minimum zoom; retained small alpha edge gaps instead of asserting rectangular valid coverage; preserved upstream layer zoom declarations separately from the extracted archive range; retained DOC licence ambiguity and quality flags. No subagents or sloop were run, per this task's explicit instruction. The parent can apply section-boundary review later.

Remaining work: parent-owned artifact delivery and final revision policy; local native style dependencies; device offline/PNG decoding tests; public-release DOC licence clarification; a validated full-route catalogue/topology; current alerts/content contracts; imagery/DEM/profile products and per-image rights. None of these is represented as complete by the fixture.
