# Real terrain test extracts

`anchorage-golden.json` contains five 9×9 post extracts and 725 expected samples from
`anchorage-terrain-2026.11.01.1`, canonical `nzvd2016-501-dm`. EPSG:4167 NZGD2000
longitude/latitude degrees; EPSG:7839 NZVD2016 metres. These are real source data,
not an independently surveyed reference. Source object identities, bounds, offsets,
encoding, original attribution and reference decoder hash are embedded. Binary
patches use base64 signed int16 little-endian and packed LSB-first validity.

© Tasman District Council; LiDAR produced by Aerial Surveys; hosted/processed by
Toitū Te Whenua LINZ. NZ capture 7–17 August 2023.
Licensed for adaptation and redistribution under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

[Source collection](https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json).
[Survey/datum record](https://portal.opentopography.org/datasetMetadata?otCollectionID=OT.012024.2193.1).
Selected source tiles: BP25_10000_0204, BP25_10000_0303, BP25_10000_0304.

Modifications: geographic post extraction from native 1 m DEM, conservative mask
erosion, decimetre quantization, then bounded 9×9 test crops, repacked masks and
Python reference interpolation. No hole filling. Lowest extracted height is −1.7 m.
Source bounds/row numbering refer to the parent 501×501 grid, row zero south.

Default JVM tests require only this resource. To reproduce it from already-local,
checksum-verified objects, run (repository root, no network):

```sh
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python shared/src/jvmTest/fixtures/elevation_reference.py --write-resources
```

See `docs/elevation-core.md` for the independent full-local parity check and limits.
