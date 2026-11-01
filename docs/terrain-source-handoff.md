# Real terrain and imagery source handoff

Verified 2026-11-01. This resolves the missing source-datum evidence from the earlier terrain research; no real DEM derivative has been built yet.

## Elevation

- [LINZ collection](https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json): Tasman – Abel Tasman and Golden Bay LiDAR 1m DEM (2023), collection ID `01HQMDGG25AWBPBT4F3T2NFRZH`, 41 item links. CC BY 4.0; Tasman District Council licensor, Aerial Surveys producer, LINZ host/processor. Capture interval 2023-08-06T12:00Z to 2023-08-16T12:00Z, corresponding to NZ dates 7–17 August. The collection provides per-item checksums and a capture-area GeoJSON with checksum/size.
- [OpenTopography distributor record](https://portal.opentopography.org/datasetMetadata?otCollectionID=OT.012024.2193.1): matching survey dates, producer and council; explicitly identifies NZTM2000/NZGD2000 horizontal EPSG:2193 and NZVD2016 vertical EPSG:7839, metres. It links the [LINZ DEM layer 115728](https://data.linz.govt.nz/layer/115728) and the original survey report below. Its derivative acknowledgement attributes the underlying dataset to Tasman District Council.
- [Aerial Surveys report](https://object.cloud.sdsc.edu/v1/AUTH_opentopography/www/metadata/NZ23_AbelTas_GB_metadata.pdf), printed page 3 / PDF page index 2, Product Deliverables: explicitly establishes NZTM2000 and NZVD2016 for all supplied spatial products, including the 1 m ground DEM, and identifies conversion from NZGD2000 ellipsoidal heights with NZGeoid16. The report's footer contains an older project/date template; its title, 2023 capture dates and distributor linkage identify the relevant survey. Preserve the report with the collection metadata instead of inferring datum from EPSG:2193 alone.

The collection extent reaches east only to 173.0857515; the existing Anchorage fixture extends to 173.10. Requested bounds must never be treated as valid elevation coverage. Retain source nodata and actual masks, including coastal gaps. Neither sea level nor interpolation across missing cells is an acceptable fallback elevation.

## Height conversion

[LINZ geoid transformation grids](https://www.linz.govt.nz/products-services/geodetic/geodetic-software-and-downloads/geoid-transformation-grids) identifies Sideris `.sid` as the authoritative NZGeoid2016 format. The linked [LINZ format repository](https://github.com/linz/New-Zealand-Quasigeoid-2016-various-formats) includes the SID ZIP and alternative GTX/other formats; its README explicitly calls the alternatives unsupported. Pin immutable revisions and checksums. Validate any parser/interpolation against official control examples and cross-check the alternate grid if used.

Keep canonical profile heights in NZVD2016. Renderer conversion is a separate derived product, with the exact geoid operation, horizontal reference-frame assumption and error budget recorded. NZGD2000 ellipsoidal height must not silently be relabelled WGS84: document or transform the frame approximation deliberately. The existing WorldWind spike accepts only its declared ellipsoidal convention and installs NoGeoid; do not accidentally apply both NZGeoid and EGM96.

## Imagery

Candidate source: [LINZ Tasman 2024–2025 0.25 m imagery collection](https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/collection.json). Earlier research established CC BY 4.0 and Tasman District Council licensing; capture and coverage for the selected items still need to be retained with the derivative. This is aerial imagery, which should be labelled accordingly in the app.

## Next acquisition

Use bounded COG range reads and overviews, with a transfer budget, validated immutable input identities and reproducible local processing. Build separately from the existing six-object Anchorage fixture/release. Prefer that same geographic area where covered, but explicitly mark partial coverage. Produce a compact geographic numeric height grid with validity, source datum, checksums and a documented decode contract, plus a raster archive usable by the 2D app and a bounded georeferenced drape for the terrain test. Select resolutions from measured size/error results rather than retaining the survey's full 1 m / 0.25 m resolution by default.

The source metadata can now support preprocessing. Real-data device rendering, coastal nodata appearance, terrain picking and performance remain separate verification steps.
