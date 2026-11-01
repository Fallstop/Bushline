# Abel Tasman full-park AVIF experiment

Completed: the full park was downloaded and encoded at native 0.25 m resolution. Manifest: [`data/abel-tasman-avif/manifest.json`](../data/abel-tasman-avif/manifest.json); measured report: [`report.json`](../data/abel-tasman-avif/report.json).

Scope: the exact Department of Conservation Abel Tasman National Park geometry, EPSG:2193, with **no buffer**. DOC's current public conservation land feature service identifies one multipart feature (NaPALIS ID 2803470), containing 44 components and no interior rings. Computed projected area is 235,615,549.43220973 m²; this is calculated from geometry, not the `Recorded_Area` attribute. Original service coordinates and attributes are retained in `provenance/boundary-nztm.geojson`.

The initially inspected superseded DOC layer explicitly says it remains maintained. Its linked replacement is accessible at [DOC Public Conservation Land FHV](https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services/DOC_Public_Conservation_Land_FHV/FeatureServer/0). The replacement's geometry has zero symmetric-difference area against the older layer. This experiment uses the replacement, owned by `DOC_admin`, item `70821c29f6c84b56bbc3f792f5d39d79`, feature OBJECTID 15870. The alternative `services-ap1` endpoint required a token and was not used. Discovery requests all exact-name national-park features, paginates by OBJECTID, and checks the result against the complete object-ID response; it does not assume one feature or discard islands.

Imagery: [LINZ Tasman 2024–2025 0.25 m RGB collection](https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/collection.json). Fifty-four native source COGs intersect the park geometry; planned full-object acquisition is 7,312,055,602 bytes. The collection's simplified capture area covers the complete park, but native alpha and the park's pixel-centre mask determine measured coverage. No older source, Basemaps API, national imagery download, NAS or cloud service is used.

Both boundary and imagery permit reuse under CC BY 4.0. Attribution: **© Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ, CC BY 4.0. Crown Copyright: Department of Conservation Te Papa Atawhai 2026.** Retrieved 1 November 2026; data may subsequently become out of date. Capture dates are NZ 6 December 2024–27 March 2025. These are aerial photos, not current conditions. The derivatives clip the park, apply lossy RGB encoding, preserve alpha losslessly, and produce conservative overviews. Raw licensing evidence and metadata receipts remain in ignored `provenance/raw/`; the small provenance files pin identities and retain licensing text.

## Measured results

Completed locally on 1 November 2026. **54 full source COGs: 7,312,055,602 bytes (7.312 GB / 6.810 GiB).** Every whole-file SHA-256 matches STAC. Received source HTTP body bytes: **7,312,055,602**; allocated source-file disk space: **7,312,162,816 bytes**. No transfer retries were needed. Retained, receipted metadata bodies total 2,272,972 bytes; that excludes initial exploratory probes, HEAD headers and transport overhead, so it is not an exact all-traffic capture.

**Native base tiles: 78,420,547 bytes (78.42 MB). All eight AVIF levels: 114,170,088 bytes (114.17 MB).** The tile index adds 5,889,665 bytes, making the reusable tile directory **120,059,753 bytes (120.06 MB / 114.50 MiB)**. There are 5,659 nonempty tiles across all levels. Allocated tile-directory disk space is **131,731,456 bytes**. The separate manifest, report, licensing/provenance and audit crops are not included in that directory total.

| Level | Pixel spacing | Tiles | AVIF bytes | Container overhead, included |
| --- | ---: | ---: | ---: | ---: |
| 0 | 0.25 m | 4,074 | 78,420,547 | 1,296,740 |
| 1 | 0.5 m | 1,116 | 25,453,681 | 386,260 |
| 2 | 1 m | 317 | 7,446,888 | 119,415 |
| 3 | 2 m | 97 | 2,089,314 | 39,230 |
| 4 | 4 m | 33 | 505,377 | 14,035 |
| 5 | 8 m | 13 | 166,903 | 5,590 |
| 6 | 16 m | 5 | 38,565 | 2,150 |
| 7 | 32 m | 4 | 48,813 | 1,720 |

Overviews alone: **35,749,541 bytes**. AVIF container overhead totals **1,865,140 bytes**, already included above, measured as file bytes minus top-level `mdat` payloads. The remainder is compressed colour/alpha media payload. The index is separate overhead; no PMTiles container was made.

Coverage: **100.000000000% of the native pixel-centre park mask** has valid source imagery. The vector park is 235.615549432 km². Its raster mask contains 3,769,845,879 pixels / 235.615367437 km²; source-valid imagery covers 3,769,845,879 pixels / 235.615367437 km². Missing source coverage is 0 pixels / 0.0000 m². The vector/raster area difference is the declared pixel-centre boundary discretization, not missing imagery. All acquired imagery is native 0.25 m; no coarser fallback was required. Native source alpha was checked to be binary.

Clipped valid RGBA pixels have a **15,079,383,516-byte uncompressed equivalent**; this is a calculation, not an additional retained lossless whole-park raster. The base output stores 4,271,898,624 pixels including transparent tile padding. The original COG archive is already **lossless WebP-compressed**, includes embedded overviews and includes land outside the park. Thus source-download versus clipped-AVIF size is a workflow/storage comparison, **not an isolated matched-scope codec compression ratio**. Original COGs and lossless audit crops remain locally.

Source acquisition: **717.23 s**. Full base-plus-overview processing: **462.76 s**, including source reads, masking, encoding, per-tile decode/alpha validation and checkpoints. The final independent validation took **78.73 s**. These are local filesystem/CPU measurements following download, not cold network, phone, map-renderer or battery timings. CPU: AMD Ryzen 9 5900X, 24 logical CPUs; four workers were used. No GPU was used.

Base-level per-tile encode median / p95: **44.84 / 137.35 ms**; decode-to-RGBA median / p95: **11.01 / 16.27 ms**. Both codec encode and dav1d decode use one thread per worker. Largest worker RSS high-water: **238.37 MiB**; this is not a measured aggregate process-tree peak. Retained allocated experiment footprint at validation: **7,483,277,312 bytes**, a lower bound on transient peak. There was no bulk scratch mosaic; only bounded tile arrays and small temporary files were used, comfortably below the 150 GiB scratch limit.

Runtime: Python 3.12.14, Pillow 12.0.0, libavif 1.3.0, dav1d [dec]:1.5.1-0-g42b2b24, aom [enc]:v3.12.1; rasterio 1.4.3, GDAL 3.9.3, NumPy 2.5.4.

Validation independently checked every source checksum, every AVIF's dimensions/checksum/decoded alpha, exact aggregate tile inventory and byte counts, and byte-identical native rebuilds/reuse for 26 interior/edge samples. The initial Anchorage PNG matches the retained full COG pixels exactly. Seven regression tests cover native seams, source and polygon holes, exact codec alpha, overview orientation/holes, resumed HTTP ranges, corrupt source/output rejection and stale checkpoint identity. `provenance/final-pairs.json` records crops extracted from the actual finished base tiles; `pairs/*-park-original.png` and `pairs/*-park-decoded.png` are aligned original/final comparisons.

## Output contract

The base level uses **native 0.25 m pixels**, with no downsampling, reprojection or detail extrapolation. It is a custom EPSG:2193 tile directory, **not renderer-ready XYZ or PMTiles**. Tiles are 1024×1024, aligned to 256 m NZTM ground cells. Level 0 filenames are `tiles/0/{floor(easting/256)}/{floor(northing/256)}.avif`; rows inside an image run north to south. The index provides every tile's bounds and checksum. Missing/excluded pixels are transparent, including excluded coastline; the park bounding rectangle is never treated as coverage.

Encoder: Pillow 12/libavif, AOM, quality 35, speed 8, 8-bit full-range RGB input converted to 4:2:0 chroma; one codec thread per worker, four processes, no GPU. Advanced AOM option `a:lossless=1` preserves alpha exactly. Explicit codec tile rows/columns 0, autotiling disabled. Quality is this encoder's scale, not a comparison with JPEG/WebP quality values. A test demonstrated that Pillow's default alpha settings altered edge masks, hence the explicit lossless alpha option and verification on every output.

Levels 1–7 have 0.5, 1, 2, 4, 8, 16 and 32 m pixels. They are generated from decoded finer AVIF children using alpha-aware BOX averaging. Alpha uses the minimum over each 2×2 child group: any missing finer pixel makes the parent transparent. This deliberately erodes thin coastal/island features rather than filling missing areas. Overview RGB is therefore another lossy generation; it is not a separate source-resolution claim. Base tiles never use a source overview.

The pilot retains original PNG, encoded AVIF and decoded PNG crops at identical positions and 0.25 m scale for the hut, forest, coast and a visibly clear path near Anchorage. Quality 30, 35 and 40 were tested. These pilot crops include source context outside the park; the final `*-park-*` pairs use the actual park mask, so most water and part of the coast crop are transparent and are not counted as park coverage. Quality 35 preserves the broad hut outline and visible clearing/path, but loses fine canopy texture, softens roof edges and introduces block-like/patchy texture; the coast becomes smoother with less small detail. It is a deliberately aggressive storage experiment, not a finding of visually lossless imagery. Aerial canopy already hides portions of tracks; no traversability or navigation claim follows from these images.

## Reproduction

All bulk data and temporary files stay under `data/abel-tasman-avif`, never `/tmp`. Existing maps environment and lock remain unchanged. Python uses `uv`, offline, without dependency installation.

```sh
cd $HOME/Documents/projects/Bushline
# Offline verification/reuse of the retained experiment:
./tooling/avif-benchmark/run.sh
# Restore missing pinned full COGs (maximum four source transfers):
./tooling/avif-benchmark/run.sh --acquire
# Explicit discovery, only when intentionally creating a new selection:
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/avif-benchmark/discover.py
# Complete checkpoint reuse audit (all tile hashes, identical inventory):
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/avif-benchmark/reuse_check.py
# Individual validation:
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python tooling/avif-benchmark/validate.py
```

Source download uses pinned strong ETags, exact Content-Length/Content-Range checks for resume, and whole-object SHA-256 against STAC before activation. A partial file is appended only under the validator; corrupt files fail closed. Metadata is also checksum-pinned where STAC supplies hashes. The download ceiling is 50 GiB; the planned complete objects are far below it. There is no whole-park uncompressed scratch mosaic.

Checkpoints pin the boundary, source selection, encoder/raster scripts, maps lock and codec identity. Reuse verifies output length and checksum and rejects a changed build identity. To intentionally change encoding, use a separate output revision; do not mix it into this tile tree. The first encode timing is retained when a completed run is reused. A full 5,659-tile reuse audit passed in 1.35 s with an identical inventory hash and unchanged original timing; see `provenance/reuse-validation.json`.

No application, UI, renderer, device, backend, NAS, deployment, Git commit or publication changes are part of this experiment. No whole-NZ compression estimate is a measured result here.

Parent sloop review found and corrected one provenance-lock defect: each entry now points to the downloaded body whose length and SHA-256 it records, with a separate `receipt_path`. All 662 bodies are checked against their receipts before lock generation. Nine offline regression tests now pass; the two added tests cover verifiable lock paths and changed-body rejection. Imagery, tile index and reported byte totals are unchanged. Fresh round-two review returned LGTM after independently checking all nine tests, all 662 entries, the generated lock and index/byte accounting. See [review ledger](abel-tasman-avif-review.md) for evidence and scope.
