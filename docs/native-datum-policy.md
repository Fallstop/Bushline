# Native coordinate and height policy

Research date: **2026-11-01 (Pacific/Auckland)**. Proposed adapter contract,
`anchorage-hiking-approx-v1`; no runtime behaviour is changed by this document.
Scope: reviewed real elevation in hiking profiles, followed by a separate real-3D
spike. This resolves the **policy choice** in the fixture's open datum gate;
loader, core review, integration and renderer acceptance remain separate gates.

**Recommendation:** allow explicit, coarse horizontal alignment for the bounded
Anchorage fixture. Keep canonical posts EPSG:4167 NZGD2000 and profile heights
EPSG:7839 NZVD2016. Preserve original DOC/OSM/GNSS coordinates. Do not require
an unknowable WGS84 epoch before showing an honestly approximate hiking profile.
Do not describe this operation as a measured or epoch-aware datum transformation.

## Established evidence and its limits

The source register below gives exact URLs and dates. Facts in this section are
external evidence; subsequent adapter choices are **Bushline recommendations**.

- **Current LINZ guidance:** its WGS84 conversion table permits equivalence with
  NZGD2000 for accuracy worse than 2 m until 2040, including when coordinate time
  is unknown. For 0.2–2 m work, an approximate year is needed, with pre/post-event
  timing in earthquake regions; finer than 0.2 m needs realisation and day-level
  epoch. It also warns that data labelled WGS84 can actually derive from NZGD2000.
  This is permission for a low-accuracy use, not a certified maximum error for
  arbitrary coordinates. [LINZ WGS84 guidance][S1]
- **Time and deformation:** NZGD2000 aligns to ITRF96 at epoch 2000.0. LINZ
  describes roughly 5 cm/year plate motion, geographically varying internal
  distortion and earthquake patches, including vertical effects. Reverse patches
  can accompany updated published coordinates. A single countrywide shift or
  extrapolated rate cannot represent these effects. [LINZ deformation model][S2]
- **EPSG declarations:** IOGP, the EPSG maintainer, identifies EPSG:4326 as a
  geographic 2D WGS84 ensemble CRS. It does not select one realisation or supply
  a coordinate epoch or height datum. [IOGP EPSG data model][S3]
- **Android:** `Location.getAltitude()` is WGS84 ellipsoidal height, valid only
  when `hasAltitude()` is true. Horizontal and vertical accuracy values are
  estimates at 68% confidence, not worst-case limits. Fix time, elapsed realtime
  and optional MSL altitude are separate fields; MSL does not establish NZVD2016.
  The API contract supplies no WGS84 realisation. [Android Location][S4]
- **Vertical conversion:** NZVD2016 is formally **normal-orthometric** (called
  orthometric in our profile docs). At the NZGD2000 position, interpolate
  NZGeoid2016 separation N: `H_NZVD2016 = h_NZGD2000 - N`, or inversely
  `h_NZGD2000 = H_NZVD2016 + N`. Neither equation produces WGS84 coordinates.
  [LINZ equations][S5], [LINZ NZVD2016 definition][S6]

The older LINZ note discusses approximately metre-level equivalence in 2016.
Use the newer dated guidance above for this decision; do not turn the historical
statement into a 2026 sub-metre guarantee. [2016 technical note][S7]

## Existing contracts that must survive integration

Read alongside [terrain-fixture.md](terrain-fixture.md),
[elevation-core.md](elevation-core.md), [terrain-spike.md](terrain-spike.md) and
[tracking-core.md](tracking-core.md). Repository observations on the research date:

| Boundary | Present meaning and required treatment |
| --- | --- |
| `geo/LatLon.kt` | Documented WGS84; `ele` has no datum. Do not infer one. |
| `geo/Nztm.kt` | Projection mathematics on GRS80. Its `LatLon` signature and series precision do not perform or validate WGS84→NZGD2000 epoch alignment. |
| `tracking/PositionFix.kt` | Provider, timestamps, reported accuracies and typed `Height`; no horizontal realisation/epoch provenance. Preserve raw fixes. |
| `tracking/TrackSection.kt` | Independent source part and typed optional elevation; horizontal frame history absent. Preserve part, revision and direction. |
| `tracking/SessionRecord.kt` | Schema version 1. Do not rewrite old observations or invent epochs on replay. |
| `elevation/ElevationGrid.kt` | `Nzgd2000Position`, EPSG:4167 input and EPSG:7839 output. Keep this strict contract. |
| `elevation/TerrainProfile.kt` | Nullable heights, interval support and partial climb. Keep them together through presentation. |

DOC acquisition requests `outSR=4326` in `tooling/maps/doc.py`; see
[map-fixture.md](map-fixture.md). This declaration is provenance, not evidence of
a particular observation frame, accuracy or epoch. OSM editing times likewise
do not identify coordinate measurement times. Generic native `LatLon` alone is
insufficient provenance; adapters must distinguish DOC, OSM, map-selected and
GNSS positions rather than assigning a realisation from the class name.

Ordinary projected-map display, including the fixture's documented GDAL/PROJ
alignment for MapLibre, is not evidence of a physical frame transformation.
Record the actual operation/pipeline and versions when available. Successful
reprojection, a round trip, sharp imagery or an EPSG label cannot close that gap.
PROJ exposes operation selection by area, accuracy, epochs and grid availability;
inspect those instead of assuming every CRS pair has a precise operation.
[PROJ projinfo][S8]

## Explicit first-release adapter policy

All identifiers here are proposed API/metadata names, not existing core types.
Use a native boundary service; add no implicit `LatLon.toNzgd2000()` extension.

1. Default is `RequireDocumentedFrame`. Verified NZGD2000 inputs can pass directly;
   a supported, explicitly selected epoch-aware transformation is another path.
   Otherwise return `DatumPolicyRequired`, not guessed canonical coordinates.
2. The hiking caller explicitly selects
   `ApproximateHorizontalAlignment(policyId="anchorage-hiking-approx-v1",
   purpose=HIKING_TERRAIN_PROFILE, acceptUnquantifiedAlignment=true)`.
   A general `allowUnknownDatum=true` flag is insufficient. This is a developer
   feature opt-in with a visible result label, not a recurring user approval dialog.
3. Its horizontal **use class is coarser than 2 m**, with no promised numerical
   total error. Only allow sources declared WGS84/4326, documented NZGD2000, or
   the application's documented WGS84 map/GNSS convention. An arbitrary unlabelled
   import, NZGD1949, projected easting/northing or unknown units still fails.
4. First area is exactly `[173.0, -41.02, 173.10, -40.92]` in longitude/latitude
   degrees, tied to `anchorage-terrain-2026.11.01.1` / `nzvd2016-501-dm` and its
   immutable height/mask hashes. No implicit extension to all Tasman. For the
   first route adapter, reject an entire part extending outside this box with
   `OutsidePolicyArea`; do not truncate it and report full-route totals. Point
   requests outside return unavailable. Mask holes inside remain ordinary gaps.
5. The implementation uses LINZ's applicability horizon, conservatively ending
   at **2040-01-01 Pacific/Auckland**, rather than disabling offline profiles at
   each new year. Review the evidence with relevant app/data releases and record
   the review date separately; there is no annual runtime renewal requirement.
   Known coordinate epochs must be decimal years in `[2000.0, 2040.0)`;
   unknown epochs are accepted **as unknown** for this coarse
   mode. This interval is an application restriction, not a claim to know DOC/OSM
   epochs. Historical known epochs outside it require another reviewed policy.
6. Apply identity to the horizontal numbers only, after axis/range/source checks.
   Within the service, construct canonical sampling positions explicitly as
   *estimated NZGD2000 query positions under this assumption*. Retain the
   unmodified source coordinates and return an envelope containing the profile
   **and** alignment record. The core has not acquired WGS84 support.
7. Revoke affected-area use when an authoritative deformation/datum update or
   known coordinate conflict invalidates the assumption. Carry revocation/version
   information in pack/app metadata; do not poll a service during offline use.
   An offline device cannot know about subsequent earthquakes: show evidence age,
   honour the applicability horizon above and never claim current ground stability.

Fresh GNSS fixes may use the same horizontal policy for approximate terrain
sampling. Retain existing `FixPolicy` checks (including 30 s age, 50 m reported
accuracy cutoff and mock rejection); these are quality filters, not guarantees.
A fix reporting <2 m can still be displayed in this deliberately coarse mode,
but that reported sensor accuracy must not become the accuracy of the DEM query.
Missing accuracy stays unknown and is not promoted to tracking acceptance.

**Nationwide answer:** official guidance supports the same coarse-use concept
in NZ in 2026. It does not establish a complete numerical error budget for these
sources nationwide, or even for Anchorage. Expand by reviewed area/pack policies,
not one universal offset or a rectangle covering all NZ territories. Audit each
pack's actual CRS, survey version, mask, event history and supported projections;
outer islands/dateline areas need their own bounds and code support. Nothing in
the Anchorage decision proves those are implemented.

**National DEM extension (2026-11-03).** `NationalDemPolicy` (`nz-dem-hiking-approx-v1`) applies the same
coarse identity alignment to the national `elevation` release layer within 166–179° E, 34–47.6° S (mainland,
Stewart Island, near-shore islands; Chathams and the antimeridian refused), with the same 2040-01-01 horizon. Heights are NZVD2016 only where every source of
every weighted pixel's cell states it; the 8 m contour DEM base is labelled unverified. The 34 m erosion
below is specific to the Anchorage fixture's reprojected grid and is not applied to the published national
grid; the positive-weight-corner rule is kept exactly. See [elevation-profiles.md](elevation-profiles.md).

## Uncertainty, coverage and labels

**Inference:** this is defensible for approximate hiking terrain context because
LINZ permits coarse alignment and we keep limitations visible. It is not a
defensible finite worst-case bound on the hiker's ground position or elevation.
Use an uncertainty ledger, not a fabricated single ± value:

| Component | What can be recorded now |
| --- | --- |
| Frame alignment | Approximation; maximum/confidence unknown. Do not assign 2 m from LINZ's use threshold or a datum-ensemble accuracy. |
| DOC/OSM geometry | Source accuracy metadata if supplied, otherwise unknown; no inferred GNSS error circle. |
| Live fix | Actual reported horizontal/vertical 68% estimates, provider, freshness and mock state. No hard bound. |
| 501² DEM processing | Existing fixture comparison: RMS 0.966 m, p95 2.246 m, max 22.078 m on its measured supported population; quantization max 0.050 m separately. |
| Physical terrain | Survey's 0.181 m open-land control RMS is not accuracy of every DEM/profile sample. Terrain change and vegetation remain separate unknowns. |
| Horizontal→height sensitivity | Depends on terrain slope and alignment/route error. No universal conversion to a vertical error budget. |
| 3D display | Geoid/frame and mesh/LOD errors are additional; no measured real-data total yet. |

Do not add unlike RMS/p95/max/68% statistics, or combine them in quadrature
without an applicable error model. A later model evaluation could bound the
**modelled frame discrepancy** over a declared area/epoch range. It would still
not bound unknown source geometry, future earthquakes or handset errors.

For approximate queries retain the canonical 34 m source-nodata erosion and
positive-weight-corner mask exactly. That erosion protects the fixture's
interpolation support; it is **not spare space certified to absorb datum/GNSS
error**. Never shift/dilate masks, snap a water point to land, nearest-fill a
missing height, interpolate over a hole or equate the bbox with coverage.
Keep valid negative/zero heights. Preserve `supportedFromPrevious` and
`ProfileClimb.Partial` even when both ends of an interval have heights.

Coverage means **support at the estimated query path**, not proof the actual
route/person lies inside surveyed ground. If a later feature needs support over
an uncertainty corridor, require a justified bound and test the whole corridor;
without that bound return unavailable for that stronger question. It need not
block the explicitly labelled nominal-path profile proposed here.

Required presentation semantics (wording may be adapted by the UI owner):

- “Terrain elevation · NZVD2016” and “Approximate route alignment”.
- Details: source survey/capture dates, approximate horizontal policy, unknown
  frame/epoch/total accuracy where applicable, grid spacing and profile sampling.
- “Observed ascent/descent on covered sections” for partial profiles; gaps drawn
  as gaps. “Complete” means sampled-path coverage, not complete terrain detail.
- Live sampling: “Terrain at approximate position”; GNSS altitude separately
  “WGS84 ellipsoid”. Neither becomes measured height above ground or sea level.

Disallow survey/cadastral output, precise terrain clearance, cliff/water-boundary
classification, tidal safety decisions, sub-2 m alignment claims, GNSS vertical
calibration, and navigation guarantees based on this approximation. Do not export
estimated positions as surveyed EPSG:4167 or EPSG:4979 data without their explicit
approximation/provenance record. Raw route/track export preserves its source frame.

## Mandatory metadata and storage boundary

Persist an adapter-owned, versioned record beside any cached derived profile;
do not overload `ElevationProvenance` or change `SessionRecord` meaning silently.

- Source kind, ID/revision/part, original CRS assertion and axis order/units,
  original coordinate values (or immutable source identity), accuracy evidence.
- Realisation and coordinate epoch **nullable**, with origin/precision when known;
  height reference independently nullable/unknown. NZGD2000 reference epoch 2000.0
  is a datum property, not the observation date of every route vertex.
- Survey/image capture interval, source edit date, acquisition time, fix time,
  policy review date and conversion time as separate fields. None automatically
  supplies a coordinate epoch. A trustworthy live GNSS fix time can document its
  measurement epoch, but cannot identify its realisation or historical DOC epoch.
- Operation kind (`identity-display-assumption`, `verified-same-frame`, or
  `epoch-aware-transform`), policy ID/version, purpose, area, expiry and any
  accepted unknowns; actual pipeline/software/model hashes for a real transform.
- Query/output frame, both canonical CRS codes, dataset revision and object
  checksums, source dates, licences/attribution and processing modifications.
- Uncertainty components with statistic/confidence/source or explicit unknown,
  profile spacing/chainage method, part/direction and mask/interval coverage.

Keep this record inseparable from the result through caches and drawing. Include
policy, source/grid revisions, geometry, part/direction and sampling in cache keys.
Expire derived caches on policy changes; raw fixes and source geometries survive.
For follow mode, reconcile chainage explicitly: both cores use the same sphere,
but projection, section clipping and interpolation semantics differ. Never copy
sample endpoints into tracking's interpolator and thereby lose hidden-hole support.

## WorldWind: a separate, explicit 3D decision

The optional fixture already contains **NZGD2000 ellipsoidal** heights. Reuse its
verified spatial NZGeoid2016 calculation; do not substitute a constant offset.
Its approximately 17 m separation in Anchorage is not a WGS84 datum correction.
Canonical route profiles always read the original NZVD2016 grid.

For accurate 3D, first calculate `h_NZGD2000 = H_NZVD2016 + N`, then transform
the complete NZGD2000 3D position to a selected WGS84 realisation at an explicit
target epoch using the modelled path below. Resample/handle mesh geometry and
mask support in the resulting frame; changing heights alone is insufficient.
Install **NoGeoid before any elevation request**. EGM96 must remain excluded.
Never add NZGeoid2016 to the candidate again. Reverse GNSS conversion requires
WGS84→NZGD2000 3D first, then subtract N; it is outside the first profile feature.

For the **bounded engineering 3D spike**, recommend an independently enabled
`ApproximateNzgd2000OnWgs84Globe` placement policy with the same area/horizon and
an explicit `acceptUnquantifiedVerticalFrameDifference=true`. It uses the NZGD2000
ellipsoidal candidate numerically on WorldWind's WGS84 globe with NoGeoid. This is
a visual placement assumption; LINZ's coarse horizontal guidance is **not** a
vertical accuracy guarantee. Label “Approximate 3D terrain placement”; no GNSS
height comparison, clearance or absolute-altitude validation is permitted.

The current `Wgs84Ellipsoidal`-only seam must continue to reject this candidate.
Before the spike, add a distinct renderer placement contract that carries source
NZGD2000 frame and assumption alongside renderer WGS84 convention; never satisfy
the seam by falsely tagging the source `Wgs84Ellipsoidal`. Persist only original
source coordinates plus explicit display derivatives, never mesh/pick positions
as surveyed coordinates. Resolve picks back through the source mask and DEM;
zero-height hole geometry and mesh LOD are not measured terrain. Store an authored
pick as an approximate map selection with policy provenance, not a GNSS fix.

## Higher-accuracy path when actually needed

This is a **modelled transformation**, not an accuracy upgrade for poor input.
For a known dynamic input, obtain observation epoch and frame evidence at the
precision appropriate to the requested use. If unavailable, stay approximate
or reobserve; no library reconstructs missing provenance.

The official path goes through ITRF96: convert the source realisation to ITRF96
at the coordinate epoch, then remove the NZGD2000 deformation at that epoch.
Reverse the process for NZGD2000→target dynamic frame, including an explicit
target epoch and the corresponding frame parameters. Use the LINZ-defined
transformation chain/conventions; do not choose an arbitrary global Helmert fit.
[LINZ ITRF conversion guidance][S9]

Pin operation direction, axis order, height units, frame-parameter versions and
the entire deformation-model dependency closure. LINZ currently lists model
**20180701**, with the downloadable package last updated **2020-01-13**, advertised
as **7.63 MB ZIP** including CSV grids, documentation and Python example. That is
a publisher's archive size, not measured native installed size. [LINZ model][S2]

PROJ's `defmodel` (since 7.1) supports the multi-component 4D operation with a
JSON master and referenced GeoTIFF grids. The published 20180701 master identifies
source EPSG:4959 and target EPSG:7907, bounding/time extents and component
checksums. It is the deformation step, **not a complete WGS84 converter**.
Its time extent is not a guarantee of future model accuracy. Evaluate component
time functions with tested software; do not manually conflate the master model's
reference fields with NZGD2000's datum epoch. [PROJ defmodel][S10], [master][S11]

Offline operation is feasible in principle with pinned local models and PROJ
resources; PROJ documents local search paths and optional network access. Require
all needed files locally, network off, explicit pipeline, and failure on missing
grids/out-of-domain epochs. Reject silent ballpark fallback. A generic
`4326→4167` call is not this contract. [PROJ resources][S12]

Prefer preprocessing known-frame static assets with LINZ tools or a validated
PROJ pipeline before considering an Android runtime dependency. Live precise
conversion would need native bindings or a separately validated implementation,
plus packaged grids/model/database. Runtime library size, full GTG closure size,
RAM, latency and a safe Anchorage crop are **unmeasured**; do not use the ZIP size
as their estimate. Crop only after proving component/nesting/interpolation halos
and control parity. No dependencies or transformation grids were acquired here.

## Acceptance plan and next implementation steps

1. Implement the bounded loader from `elevation-core.md` and the policy envelope
   above. Validate hashes/lengths before allocation, keep CRS declarations strict
   and require explicit policy selection. No WorldWind dependency is needed.
2. Test null-policy rejection; source/axis rejection; exact bbox edges/outside;
   expired/revoked policy; known out-of-range epochs; unknown epoch preserved;
   unchanged source coordinates/heights and deterministic derived provenance.
3. Run existing real-patch parity through the adapter. Include exact posts,
   negative/zero values, invalid positive-weight corners, coastal holes and two
   valid endpoints separated by an unsupported interval. Assert no mask growth,
   no cross-gap line/climb, and outside-area parts are not silently shortened.
4. Test profile/follow chainage for forward/reverse sections and duplicates.
   Verify labels/metadata and caches survive offline reload; no GNSS ellipsoid
   height or DOC Z is substituted for NZVD2016 terrain height. Distinguish sensor
   68% accuracy from unknown query/profile accuracy, including a <2 m fix.
5. Separately test the 3D assumption contract: strict seam still rejects the
   candidate, geoid applied exactly once, NoGeoid installed before queries, EGM96
   untouched, same mask/pick rejection, profiles invariant to mesh/LOD/exaggeration.
   Visual/device validation remains the native owner's later work.
6. Only if precise alignment is requested, obtain suitable input provenance,
   pin the official model/operation and validate independent LINZ control outputs,
   multiple epochs, pre/post-earthquake cases, inverse direction and missing-grid
   failure. Round-trip agreement alone is insufficient validation.

No code/device tests or independent delegate review were run for this document.
Remaining unknowns are source realisations/epochs, source geometry accuracy,
combined physical error, real-3D vertical alignment and native runtime costs;
none prevents the explicitly scoped approximate profile implementation.

## Primary source register

All sources checked **2026-11-01**. Dates below are publication/update dates,
not coordinate epochs. Some LINZ pages returned 403 to direct web opening; their
official indexed text was readable. The EPSG registry also blocked direct access;
IOGP's own EPSG explanation is used instead of treating epsg.io as primary evidence.

| Ref | Publisher/date observed | Evidence |
| --- | --- | --- |
| S1 | LINZ, updated 2026-02-18 | [WGS84↔NZGD2000 guidance][S1] |
| S2 | LINZ, page date not exposed; package updated 2020-01-13 | [Deformation, events and current download][S2] |
| S3 | IOGP/EPSG, published 2020-02-13 | [Ensemble/CRS data model][S3] |
| S4 | Android, updated 2026-08-03 UTC | [Location API][S4] |
| S5 | LINZ, updated 2024-04-05 | [Height conversion equations][S5] |
| S6 | LINZ, date not exposed; datum implemented 2016-06-27 | [NZVD2016 definition][S6] |
| S7 | LINZ, text refers to August 2016 | [Historical WGS84 accuracy note][S7] |
| S8 | PROJ stable docs, served as 9.9.0; page date not exposed | [Operation inspection][S8] |
| S9 | LINZ, updated 2024-04-05 | [ITRF↔NZGD2000 procedure][S9] |
| S10 | PROJ stable docs, 9.9.0; functionality since 7.1.0 | [4D defmodel][S10] |
| S11 | PROJ CDN, model publication 2018-07-01 | [20180701 JSON metadata][S11] |
| S12 | PROJ stable docs, 9.9.0; page date not exposed | [Offline resources/network behaviour][S12] |

[S1]: https://www.linz.govt.nz/guidance/geodetic-system/understanding-coordinate-conversions/geodetic-datum-conversions/transformations-between-wgs84-and-nzgd2000
[S2]: https://www.linz.govt.nz/guidance/geodetic-system/coordinate-systems-used-new-zealand/geodetic-datums/new-zealand-geodetic-datum-2000-nzgd2000/new-zealand-geodetic-datum-2000-deformation-model
[S3]: https://www.iogp.org/blog/epsg/upgrade-of-epsg-dataset-data-model/
[S4]: https://developer.android.com/reference/android/location/Location
[S5]: https://www.linz.govt.nz/guidance/geodetic-system/understanding-coordinate-conversions/height-datum-conversions/equations-vertical-datum-transformations
[S6]: https://www.linz.govt.nz/guidance/geodetic-system/coordinate-systems-used-new-zealand/vertical-datums/new-zealand-vertical-datum-2016-nzvd2016
[S7]: https://www.linz.govt.nz/sites/default/files/ngo_accuracy-of-world-geodetic-system-1984-transformations.pdf
[S8]: https://proj.org/en/stable/apps/projinfo.html
[S9]: https://www.linz.govt.nz/guidance/geodetic-system/understanding-coordinate-conversions/geodetic-datum-conversions/transformations-between-itrf-and-nzgd2000
[S10]: https://proj.org/en/stable/operations/transformations/defmodel.html
[S11]: https://cdn.proj.org/nz_linz_nzgd2000-20180701.json
[S12]: https://proj.org/en/stable/resource_files.html
