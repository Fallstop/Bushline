# Attributed canonical loader test data

These small files are required offline host-test inputs, independent of ignored
objects. No test downloads data. The two gzip files (66,094 bytes total) are the
unaltered default 501² NZVD2016 product from
`data/anchorage-terrain/manifest.json`, revision `anchorage-terrain-2026.11.01.1`.
The manifest here is an exact snapshot. Its optional grids/imagery are metadata
only: those binary objects are neither bundled here nor opened by the loader.
The SHA256SUMS sidecar records test-file identities; production independently
pins encoded object hashes and sizes in `AnchorageTerrain`.

© Tasman District Council; LiDAR produced by Aerial Surveys; hosted/processed by
Toitū Te Whenua LINZ. [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
NZ capture: 7–17 August 2023. Source collection:
https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json
Survey/datum record:
https://portal.opentopography.org/datasetMetadata?otCollectionID=OT.012024.2193.1

Modifications: bounded DEM crop; native 1 m source-pixel samples into geographic
NZGD2000 posts; conservative 34 m nodata erosion; decimetre quantization; packed
validity; gzip. No void filling. These data remain NZVD2016, not GNSS altitude.

`anchorage-golden.json` is copied unchanged from the shared JVM test resources:
five attributed 9×9 crops/repacked extracts and 725 reviewed Python decoder
queries. See `shared/src/jvmTest/resources/elevation/README.md` and its existing
fixture generator for the original offsets, method and regeneration. Tests omit
queries outside an extract's bbox when comparing against the full canonical grid;
such nulls describe the extract boundary, not full-grid unavailability.

To update, copy only locally available, reviewed canonical files and regenerate
this sidecar with `sha256sum`. A new product requires a deliberate production
contract/review change; tests must not download or accept a new hash automatically.
