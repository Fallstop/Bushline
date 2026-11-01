# Shared elevation and gap-aware profiles

Implemented in `shared/src/commonMain/kotlin/nz/bushline/shared/elevation/`.
Pure common Kotlin; no runtime filesystem, gzip, network, GDAL or new dependency.
Existing `route.ElevationProfile`, geo and tracking contracts remain unchanged.
Native integration is **gated**, not enabled by this implementation.

## Exact integration contract

1. The adapter accepts a reviewed manifest grid, verifies the encoded sizes and
   SHA-256 identities, and bounds decompression **before** constructing the core.
   Populate `ElevationGridSpec` from metadata, not guessed dimensions. Validate
   row-major layout, west-to-east columns, inclusive boundary posts, gzip format
   and zero-padded LSB-first validity. Supply source attribution and modifications
   through `ElevationProvenance`; its hash fields identify the encoded source
   objects, not a cryptographic check performed by the common core.
2. Construct `ElevationGrid(spec, provenance, decodedHeights, decodedMask)` once
   per loaded grid. It copies both arrays once, validates exact decoded lengths
   and mask padding, and counts valid posts. No per-query whole-grid conversion.
   Accepted encoding is signed int16 little-endian (`<i2`, `little`), rows south
   to north. Other encodings/orders/CRSs throw `IllegalArgumentException`.
3. Positions are **`Nzgd2000Position(longitude, latitude)`**, EPSG:4167 degrees.
   `sample(position)` or `sample(longitude, latitude)` returns nullable **EPSG:7839
   NZVD2016 metres**. Raw non-finite/outside coordinates return null; constructing
   an invalid/non-finite position throws. Outside rectangle and unsupported mask
   both mean unavailable. Valid zero and negative heights remain valid.
4. `TerrainProfiles.generate(grid, vertices, ProfileSampling(20.0, 20_000))`
   handles **one continuous NZGD2000 part**. Never flatten disconnected parts.
   `TerrainProfile` retains the spec (both CRS identifiers), provenance and
   requested sampling policy. There is no implicit conversion from `LatLon`,
   `TrackVertex`, `PositionFix`, or the legacy full-coverage profile.
5. Draw `samples` using `distanceMetres` and nullable `elevationMetres`; break a
   line whenever `supportedFromPrevious` is false, **even with two valid endpoint
   heights**. The first sample always has that flag false. `samples` is a defensive
   list snapshot; keep one for drawing. `elevationAt(distanceMetres)` does binary
   search and linear height interpolation only within supported intervals. Exact
   known endpoints remain queryable beside a gap. Non-finite/outside chainages,
   missing points and unsupported interval interiors return null, never zero.
6. Branch on `ProfileClimb.Complete(ascentMetres, descentMetres)` versus
   `ProfileClimb.Partial(observedAscentMetres, observedDescentMetres)`.
   Partial values describe only supported intervals and **must never be labelled
   full-route ascent/descent**. There is deliberately no common `ascent` accessor
   or conversion to the old `ElevationProfile`. Missing minima/maxima are null.

A native loader must implement step 1; the bounded gzip implementation in
`ElevationFixtureTest` is a JVM **test seam**, not a production storage adapter.
Decoded common input is capped independently of compressed size.

## Coverage, interpolation and limits

Grid interpolation is bilinear. Every positive-weight corner must be valid;
zero-weight neighbours do not invalidate an exact post or grid edge. Like the
reviewed Python decoder, values within `1e-9` **grid-index units** of an integer
snap to that post/line to absorb degree arithmetic roundoff. This is not a spatial
coverage expansion outside the bounds: outside coordinates are rejected first.

Each route segment is divided into `ceil(segmentLength / spacingMetres)` equal
intervals; endpoints and every nonduplicate route vertex are retained. Consecutive
zero-length segments collapse to one sample. Reversing the input reverses the
sampling positions and swaps ascent/descent (up to floating-point roundoff).
Single-point/all-duplicate routes yield one sample at zero distance. Empty routes
are rejected. A cap violation throws; the implementation never truncates a route
or silently increases spacing. The last sample is the exact last nonduplicate
vertex and carries the total chainage.

Chainage uses a sphere of radius 6,371,008.8 m on the **NZGD2000 angles**. Position
interpolation is linear in longitude/latitude within each segment and chainage
is proportional to the segment's spherical length. This is an explicit hiking
approximation, not an ellipsoidal geodesic, 3D terrain distance, coordinate
transformation or equality guarantee with the tracking projection. Before follow
integration, choose and reconcile one chainage model across profile and tracking.

For every sampled interval the core traverses its grid-cell boundaries and checks
all posts in each span's coordinate envelope, applying the point sampler's
monotone snapping to the envelope limits. This includes posts that gain positive
weight near a snap-tolerance transition; a single midpoint can miss those posts.
Grid-line paths need only their positive-weight posts. A coarse interval crossing
a hole is unsupported even if both endpoint elevations exist. The envelope may
conservatively include posts whose x/y weights are positive at different positions;
it never treats a midpoint alone as proof of coverage.

`ProfileCoverage.complete` means all sampled heights and all intervening paths
have grid support. `validSamples / totalSamples` is a sample count, not area or
distance coverage. `supportedDistanceMetres` sums **whole supported sample
intervals**. An interval with any gap contributes zero, including its locally
valid portions: this is conservative and sampling-resolution dependent, not the
exact distance inside the mask. `distanceFraction` divides that sum by total
chainage and is null for a zero-length route. A known single point can be complete
with zero ascent; an unknown single point has partial climb and no elevation.

Climb sums positive/negative differences only on supported adjacent intervals,
with no hysteresis, smoothing or cross-gap carry. Even a complete result is a
**sample-resolution estimate**, not complete terrain detail: missed peaks,
quantization and route geometry affect climb. It is distinct from the legacy
profile's 4 m hysteresis. Do not compare NZVD2016 terrain heights with GNSS
ellipsoidal heights.

Hard bounds (all enforced before large allocations or within bounded work):

| Resource | Limit |
| --- | --- |
| Grid dimensions | Each 2–4096, product ≤1,100,000 posts |
| Scale | Finite, >0 and ≤1000 metres/unit; bounds profile arithmetic |
| Decoded bytes | Exactly `posts*2` heights and `(posts+7)/8` mask |
| Core retained bytes at default 501² | 502,002 + 31,376 = 533,378 payload bytes, plus object overhead |
| Route input | 1–10,000 vertices, latitude strictly between −85° and 85° |
| Segments | ≤20 km each; longitude jumps ≥180° rejected; no dateline/polar route support |
| Total route | ≤500 km |
| Samples | User cap 2–20,000; default 20,000; finite spacing >0 |
| Coverage work | 200,000 budget units/profile; one endpoint-pair check plus one per cell span |

Point sampling is O(1) with at most four post reads. Generation is O(vertices +
samples + visited cell spans) with O(vertices + samples) working storage and a
shared coverage-work cap. Height queries by chainage are O(log samples) and do
not copy samples or grids. Construction makes one owned copy of each byte array;
callers should release their decompression buffers. Coordinate/metadata/cap
errors throw `IllegalArgumentException`; coverage gaps are ordinary nullable data.

## Canonical data and accuracy

Authority: [`manifest.json`](../data/anchorage-terrain/manifest.json),
[`terrain-fixture.md`](terrain-fixture.md) and the
[reviewed Python decoder](../tooling/terrain/decoder.py).
`anchorage-terrain-2026.11.01.1` / `nzvd2016-501-dm`: EPSG:4167 horizontal,
EPSG:7839 vertical, 501×501 posts, bounds `[173, -41.02, 173.10, -40.92]`,
row zero south, scale 0.1 m. Encoded heights 65,688 bytes, validity 406 bytes;
99,828 valid posts. The rectangle is not coverage. Canonical object hashes:

- Heights: `ec30cda6c292783ad0d5824b6c92ddb8d2e325626c54d0e69d3c1c1dcd284b02`
- Mask: `d87e30e10aa7f1884ff80abacfa7c90a0691b7ee3ccee3784b70a2383d2e8677`

Source: [LINZ collection](https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json),
[survey/datum record](https://portal.opentopography.org/datasetMetadata?otCollectionID=OT.012024.2193.1).
© Tasman District Council; Aerial Surveys producer; Toitū Te Whenua LINZ
host/processor; [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
Capture 7–17 August 2023 NZ. Preserve this attribution in downloaded/native data.
Modifications include native 1 m pixel sampling into geographic posts, conservative
34 m nodata erosion, decimetre quantization and gzip; test resources additionally
crop/repack small patches. No zero filling or coastal coverage expansion.

Decoder parity validates implementation, **not physical accuracy**. The fixture
reports 501² bilinear discretization RMS 0.966 m, p95 2.246 m, maximum 22.078 m on
its supported reference population; decimetre quantization max 0.050 m separately.
The survey's 0.181 m open-land control statistic is not a derived-grid accuracy
claim. See the fixture document for populations/methods; no combined physical
accuracy, battery, Android or native-rendering performance claim is made here.

## Validation and reproduction

Default tests are independent of ignored terrain objects and network. The
29,830-byte attributed golden JSON contains five 9×9 real patches and **725**
Python expected samples, including negative heights and mixed coastal support.
Its [README](../shared/src/jvmTest/resources/elevation/README.md) records licence,
source, offsets and regeneration. Common tests cover analytic interpolation,
endianness/row direction/mask/padding, exact edges, invalid input, route endpoints,
reversal, duplicates, hidden holes, partial climb and resource caps.

```sh
JAVA_HOME=$HOME/.local/share/bushline/jdk21 \
ANDROID_HOME=$HOME/Android/Sdk \
./gradlew :shared:jvmTest --offline --max-workers=4 \
  -Pkotlin.incremental=false -Pkotlin.compiler.execution.strategy=in-process
```

Optional full-local parity requires the existing ignored objects (no acquisition).
It verifies encoded lengths/hashes and the canonical manifest identity, compares
all **251,001 posts plus 5,000 seeded interpolation/outside queries** against Python,
and checks all **99,828 valid posts**. Explicitly requested missing inputs fail.

```sh
UV_PYTHON_DOWNLOADS=never uv run --offline --no-sync --project tooling/maps \
  python shared/src/jvmTest/fixtures/elevation_reference.py \
  --full-output /tmp/bushline-elevation-reference.csv
BUSHLINE_TERRAIN_REFERENCE=/tmp/bushline-elevation-reference.csv \
BUSHLINE_ELEVATION_BENCHMARK=1 \
JAVA_HOME=$HOME/.local/share/bushline/jdk21 \
ANDROID_HOME=$HOME/Android/Sdk \
./gradlew :shared:jvmTest --offline --max-workers=4 --rerun-tasks \
  -Pkotlin.incremental=false -Pkotlin.compiler.execution.strategy=in-process
```

`--rerun-tasks` is intentional: environment-controlled optional checks are not
Gradle task inputs. The optional benchmark warms up 200,000 queries then executes
1,000,000 fixed mixed valid/missing queries; HotSpot thread allocation counters
include nullable-height boxing. A Linux desktop JDK 21.0.13 run on 2026-11-01
measured **21.52 ms**, **9,422,256 allocated bytes** (~9.42 bytes/query), checksum
`1.0388172650008436E7`. This is one warmed desktop run, not a device, cold-load,
battery or stable performance guarantee. The grid payload is retained once;
allocation does not grow with grid size per query.

## Remaining native gates

Review correction: the near-grid-line support regression failed on the previous
midpoint implementation. Envelope checks now cover both coordinate axes and route
directions; a separate test preserves constant-axis snapping along a valid grid
line. All 48 shared JVM tests pass after the correction. The earlier full-fixture
point-query parity remains applicable; point sampling is unchanged. See
[review ledger](elevation-core-review.md).

- Establish an explicit, reviewed WGS84 realisation/epoch → NZGD2000 policy or
  accept a documented bounded display approximation. The existing WGS84 route
  and GNSS coordinates must not merely be wrapped in `Nzgd2000Position`.
- This core offers **no datum conversion**. The optional NZGD2000 ellipsoidal
  grid is not WGS84, is not default and is rejected by this vertical CRS contract.
  No comparison to GNSS ellipsoidal height and no automatic geoid correction.
- Build the bounded manifest/storage adapter, preserve attribution and provenance,
  reconcile chainage with follow mode, and render supported intervals/gaps truthfully.
  Do not feed sample endpoints alone into tracking's interpolator: it lacks this
  interval-support contract and could bridge an internal hole.
- Parent runs sloop before UI integration. Android/native tests, device performance,
  storage lifecycle, offline installation and wider coverage remain separate work.
