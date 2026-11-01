# Canonical elevation loader and explicit alignment adapter

Implemented only in shared `elevationpolicy/`, Android `elevation/`, and their
host tests/resources. This is the next non-UI integration seam; route/follow UI,
installation, storage lifecycle and native profiles are not complete. Parent
sloop review is complete and clean. No device validation or performance claim.

## Native entry point

```kotlin
val terrain: TerrainAdapter = CanonicalTerrainLoader.load(manifestStream) { id ->
    ownedObjectStore.open(id.objectName) // trusted enum name, never manifest localPath
}
val context = PolicyContext(
    aucklandDate = PolicyDate(2026, 11, 1), // caller supplies current Pacific/Auckland date
    version = AnchorageAlignmentPolicy.VERSION,
    revoked = false,                       // reviewed app/pack state, not a network poll
    revocationRevision = "app-policy-release-1",
)
val policy = HorizontalPolicy.ApproximateHorizontalAlignment(
    policyId = AnchorageAlignmentPolicy.ID,
    purpose = TerrainPurpose.HIKING_TERRAIN_PROFILE,
    acceptUnquantifiedAlignment = true,
)
val result = terrain.profile(sourceIdentity, originalPartCoordinates, context, policy,
    ProfileSampling(spacingMetres = 20.0, maxSamples = 20_000))
```

Run loading/profile generation on a caller-owned worker. Load once and reuse the
adapter. The common layer has no filesystem, network, device clock or Android
UI dependencies. Point sampling reads at most four posts, never converts a grid
per query. `CanonicalTerrainLoader.loadGrid` is available for strict NZGD2000 core
consumers. `TerrainAdapter(grid)` requires canonical spec/provenance/count, but
is **not a cryptographic verifier**: callers must supply a grid from the loader,
not a hand-built grid with asserted hash labels. Similarly, a source labelled
`VERIFIED_NZGD2000` must actually have the stated evidence; the adapter cannot
independently authenticate a caller's assertion.

The resolver receives only `CanonicalTerrainObject.HEIGHTS` or `.VALIDITY`, with
fixed hash, byte count and hash-named object name. It returns a fresh stream whose
ownership transfers to the loader. All supplied/opened streams are closed on
success and failure. The caller can map these enum identities to private immutable
objects, resources or another existing storage abstraction. There is no arbitrary
path resolver, automatic repair, network fetch or fallback grid selection.

Original repository-relative manifest paths are accepted **only** at their exact
canonical spellings, checked as metadata, then mapped to the trusted enum. They
are never resolved on disk. Other manifest grids and imagery are not opened.
The optional NZGD2000 ellipsoidal candidate is never a profile fallback.

The loader requires revision `anchorage-terrain-2026.11.01.1`, grid
`nzvd2016-501-dm`, default membership and exact coordinate/format contract:
EPSG:4167 longitude/latitude degrees, EPSG:7839 metres, inclusive boundary posts,
501×501, row-major south-to-north, west-to-east, signed little-endian int16 at
0.1 m/unit and LSB-first validity with zero padding. Bounds are exactly
`[173, -41.02, 173.10, -40.92]`. Pinned metadata includes attribution/licence and
modifications. Retained provenance adds explicit capture dates, collection URL
and the 34 m default erosion; it does not treat imagery capture as DEM capture.

Before JSON parsing, reads stop at 65,536 bytes plus one over-limit probe; UTF-8
must be valid, nesting ≤16, string tokens ≤4096 characters, and duplicate keys
(including escaped duplicates) are rejected. Selected grid fields cannot silently
override global row/axis metadata. Encoded reads are bounded by fixed trusted
sizes, not manifest claims: 65,688 and 406 bytes. SHA-256 is checked before inflate:

- Height: `ec30cda6c292783ad0d5824b6c92ddb8d2e325626c54d0e69d3c1c1dcd284b02`
- Validity: `d87e30e10aa7f1884ff80abacfa7c90a0691b7ee3ccee3784b70a2383d2e8677`

Inflate accepts one simple gzip member (the canonical header has no optional
fields), with fixed 502,002/31,376-byte output allocations and a one-byte overflow
probe. It rejects truncated deflate/trailers, extra output, trailing bytes,
concatenated members, CRC/ISIZE errors, wrong decoded lengths, padding and valid
post count (99,828). Buffers are bounded; the core owns one copy of each decoded
array. Load failures throw `ElevationLoadException` with a stable reason:
`MANIFEST`, `ENCODED_SIZE`, `ENCODED_HASH`, `GZIP`, `DECODED`, or `IO`. No failure
invents coverage. Resolver implementations should report missing objects via
`IOException`; unrelated programmer exceptions are not swallowed.

## Source and policy contract

Supply `SourceIdentity` and `SourceCoordinate(first, second, height?)` explicitly.
No `LatLon`/fix/track extension relabels WGS84 as NZGD2000. Source kind, ID,
revision, part, direction, frame assertion/evidence, axes and units are retained.
Only longitude/latitude degrees are supported. Unknown frames/kinds, missing
frame evidence, projected inputs, NZGD1949, wrong axes and units fail. All numbers
must be finite and geographic ranges valid. Metadata strings are bounded to 2048
characters; invalid metadata/date/epoch constructors throw `IllegalArgumentException`.
Route APIs reject empty or >10,000-vertex parts before copying. Core segment,
length, sample and coverage-work caps still apply (`ROUTE_LIMIT` on failure).

Default `RequireDocumentedFrame` accepts only documented, verified NZGD2000
geometry, recording `VERIFIED_SAME_FRAME` and `documented-nzgd2000-same-frame-v1`.
WGS84 requires explicit developer selection of the named policy and purpose;
`acceptUnquantifiedAlignment=false` fails. Permitted source kinds are documented
WGS84/4326 geometry, DOC outSR4326, OSM, map selection and GNSS. The application's
WGS84 convention without a 4326 assertion is restricted to map selection/GNSS.
The point purpose is `HIKING_TERRAIN_POINT`; profile/point purposes cannot be mixed.
No epoch-aware transformation is implemented.

Approximate operation: `IDENTITY_DISPLAY_ASSUMPTION`,
`anchorage-hiking-approx-v1`, version 1. It preserves horizontal numbers while
explicitly treating the internal query as estimated NZGD2000. Evidence review
is 2026-11-01; applicability is before **2040-01-01 Pacific/Auckland**. Context
dates before evidence review also fail. There is no annual renewal or hidden
clock/network. The caller must convert its date to Auckland before construction;
passing a UTC calendar date around midnight does not fulfil this contract.
Version mismatch, revocation and horizon failure are structured policy failures.
The same-frame path does not depend on the coarse assumption's horizon/revocation.

Known epochs in coarse mode must lie in `[2000.0, 2040.0)` and carry origin and
precision. Null epoch/realisation/accuracy remain null. A known realisation needs
its evidence. Source capture/edit, acquisition and fix timestamps stay separate;
none infer epochs, even on replay. Output retains the injected evaluation date,
evidence review, horizon/timezone, revocation revision and immutable grid identity.

The policy's use class is coarser than 2 m; **2 m is not a maximum error**.
Alignment and combined physical terrain accuracy remain explicitly unknown.
Source height/reference are preserved but never sampled, calibrated or compared
against terrain. No GNSS altitude conversion, geoid operation or WorldWind path
exists here. A trusted GNSS timestamp may be supplied as explicit epoch evidence;
it cannot establish a realisation. Existing `FixPolicy` filtering remains the
caller's responsibility (freshness, reported accuracy, mock state and acceptance).
The adapter does not turn a <2 m reported fix accuracy into DEM-query accuracy.

## Result and later route/follow integration

`AdapterResult.Success<AlignedTerrainProfile>` contains a `TerrainProfile` and
its `AlignmentRecord` together, plus defensively retained original coordinates.
Keep this envelope together through drawing/caching; do not retain only height
samples. The source coordinate getter returns a bounded defensive snapshot;
keep one when needed. Source identity is immutable. Profile sampling/coverage,
canonical CRS/spec/provenance, source unknowns, operation/policy/purpose, exact
policy area, dates and uncertainty language are available within the envelope.

Every route vertex must be inside the exact closed bbox; one outside vertex
rejects the **entire part** with `OUTSIDE_POLICY_AREA`. Segments are linear in
angles and the bbox is convex, so no clipping or interior area extension occurs.
Independent route parts must be requested independently. Point success with
`elevationMetres=null` means ordinary unavailability outside the bbox or at a
mask gap. Source/coordinate/policy errors are `AdapterResult.Failure`, not gaps.
Mask holes, valid zero and negative heights retain their core meanings.

Render `profile.samples` with nullable heights and **`supportedFromPrevious`**.
Break lines at false intervals even when both endpoint heights exist. Preserve
`ProfileClimb.Partial` and label its values observed ascent/descent on supported
sections. `AlignedTerrainProfile.elevationAt` delegates to the core's gap-aware
binary search. Complete coverage means support on the estimated sampled path,
not real ground certainty, exact terrain detail or an uncertainty corridor.
Required labels remain “Terrain elevation · NZVD2016” and “Approximate route
alignment” (or “Terrain at approximate position” for point use).

Follow integration remains gated: reconcile part selection, direction, clipping,
duplicates and chainage with tracking first. Core chainage uses radius 6,371,008.8 m
and linear angular segment interpolation. Tracking's projection/interpolation
semantics differ despite the same sphere. Never convert this envelope into legacy
`ElevationProfile` or copy endpoints into tracking's gap-unaware interpolator.
Test forward/reverse sections and route/fix chainage agreement before enabling it.

No persistence stack was added. Future derived-cache identity must include:
source kind/frame/evidence, ID/revision/part/direction, original geometry including
order/duplicates and epoch/realisation, grid revision/ID/both hashes/spec, operation,
policy ID/version/purpose/opt-in, revocation revision, and profile sampling/chainage
algorithm version. Preserve the complete provenance beside cached profiles and
recheck current injected policy state/date before reuse. Version/revocation changes
and the horizon invalidate approximate derived profiles; raw geometry/fixes survive.
A cache is not authority to bypass policy checks, nor evidence of current ground
stability. These rules require no background network.

## Host verification

Default tests use the attributed 66,094-byte canonical gzip pair, an exact manifest
snapshot and the existing small golden extracts copied into Android test resources.
Rights/source/modifications and SHA-256 sidecar are in
`androidApp/src/test/resources/elevation/README.md`. No large fixture, ignored
object, acquisition or environment opt-in is needed for valid canonical loading.
The optional full-local Python comparison remains the existing shared-core test;
this adapter adds no acquisition path.

```sh
JAVA_HOME=$HOME/.local/share/bushline/jdk21 \
ANDROID_HOME=$HOME/Android/Sdk \
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest --offline --max-workers=4 \
  -Pkotlin.incremental=false -Pkotlin.compiler.execution.strategy=in-process
```

Tests cover encoded size/hash corruption and stream ownership, hostile/bounded
JSON/path/metadata, strict gzip caps/truncation/tails/CRC, mask padding, default
policy rejection and explicit source/purpose, immutable originals/unknown epochs,
exact edges/outside parts, 2040 horizon/revocation/known epochs, and real coastal
holes/negative/zero heights through the adapter. Golden expected samples come
from the reviewed Python decoder, not invented terrain. Real valid endpoints
across a hole remain unsupported with partial climb and null interior chainage,
in both directions. This demonstrates semantics, not physical accuracy.

Verified 2026-11-01 with JDK 21, offline Gradle, four workers, in-process compiler
and incremental compilation disabled: **59 shared JVM tests** (48 existing + 11
policy tests) and **102 Android host tests** (91 existing + 11 loader/real-adapter
tests), zero failures/errors/skips in each target's XML. Android was rerun after
concurrent imagery compilation settled and the real-gap test was pinned to actual
canonical posts `(column 193, row 24)` and `(216, 386)` across a coastal indentation.
The test verifies missing support at 20% of that segment, valid endpoints, and
unsupported interpolation in both directions. No device suite was run.

All four fixture SHA-256 sidecar entries verified. Owned Kotlin files are below
400 lines, trailing whitespace checked, and the comment pass keeps only contract
and non-obvious rationale comments. No root/build, UI, core/route/tracking,
source-pipeline, cloud, NAS or Git changes were performed by this implementation.
Parent sloop completed cleanly after two rounds. Later follow/UI integration remains outstanding.

Review correction: malformed UTF-8 now maps to `MANIFEST` at the validation
boundary rather than falling through to storage `IO`. Regression assertions
distinguish malformed text, oversized encoded input and actual stream failures.
All 11 affected elevation host tests pass after the correction; unaffected
suites were not repeated. See [review ledger](elevation-adapter-review.md).
