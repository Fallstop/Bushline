package nz.bushline.shared.elevationpolicy

import nz.bushline.shared.elevation.*

class AlignmentRecord internal constructor(
    val operation: AlignmentOperation,
    val policyId: String,
    val policyVersion: Int,
    val purpose: TerrainPurpose,
    val context: PolicyContext,
    val source: SourceIdentity,
    val grid: ElevationGridSpec,
    val terrain: ElevationProvenance,
    val evidenceReviewed: PolicyDate = AnchorageAlignmentPolicy.EVIDENCE_REVIEWED,
    val evidenceUrl: String = AnchorageAlignmentPolicy.EVIDENCE_URL,
    val approximationHorizonExclusive: PolicyDate? = null,
    val horizonTimeZone: String = "Pacific/Auckland",
    val alignmentAccuracy: String = "Unknown; no numerical total error bound",
    val terrainAccuracy: String = "Unknown physical total; processing statistics are not a total accuracy",
    val coverageMeaning: String = "Support at the query path; no uncertainty corridor guarantee",
    val chainageMethod: String = "Sphere radius 6371008.8 m; linear longitude/latitude segments",
)

class AlignedTerrainProfile internal constructor(
    val profile: TerrainProfile,
    val alignment: AlignmentRecord,
    coordinates: List<SourceCoordinate>,
) {
    private val originals = coordinates.toTypedArray()
    val sourceCoordinates: List<SourceCoordinate> get() = originals.toList()
    fun elevationAt(distanceMetres: Double): Double? = profile.elevationAt(distanceMetres)
}

class AlignedTerrainPoint internal constructor(
    val elevationMetres: Double?,
    val sourceCoordinate: SourceCoordinate,
    val alignment: AlignmentRecord,
)

/** Supply only a grid verified by the canonical loader, not caller-asserted hash labels. */
class TerrainAdapter(private val grid: ElevationGrid) {
    init {
        require(grid.spec == AnchorageTerrain.spec && grid.provenance == AnchorageTerrain.provenance)
        require(grid.validPosts == AnchorageTerrain.VALID_POSTS)
    }

    fun profile(
        source: SourceIdentity,
        coordinates: List<SourceCoordinate>,
        context: PolicyContext,
        policy: HorizontalPolicy = HorizontalPolicy.RequireDocumentedFrame,
        sampling: ProfileSampling = ProfileSampling(),
    ): AdapterResult<AlignedTerrainProfile> {
        if (coordinates.size !in 1..TerrainProfiles.MAX_VERTICES) return failure(AdapterFailure.ROUTE_LIMIT)
        val decision = align(source, context, policy, TerrainPurpose.HIKING_TERRAIN_PROFILE)
        if (decision is AdapterResult.Failure) return decision
        // Bound before copying; preserve the input part and direction, including duplicate vertices.
        val originals = coordinates.toList()
        if (originals.any { !valid(it) }) return failure(AdapterFailure.INVALID_COORDINATE)
        if (originals.any { !AnchorageTerrain.contains(it.first, it.second) })
            return failure(AdapterFailure.OUTSIDE_POLICY_AREA)
        val positions = originals.map { Nzgd2000Position(it.first, it.second) }
        val profile = try { TerrainProfiles.generate(grid, positions, sampling) }
        catch (_: IllegalArgumentException) { return failure(AdapterFailure.ROUTE_LIMIT) }
        return AdapterResult.Success(AlignedTerrainProfile(profile,
            (decision as AdapterResult.Success).value, originals))
    }

    /** A null elevation is ordinary unavailability (outside bbox or inside a mask gap). */
    fun point(
        source: SourceIdentity,
        coordinate: SourceCoordinate,
        context: PolicyContext,
        policy: HorizontalPolicy = HorizontalPolicy.RequireDocumentedFrame,
    ): AdapterResult<AlignedTerrainPoint> {
        val decision = align(source, context, policy, TerrainPurpose.HIKING_TERRAIN_POINT)
        if (decision is AdapterResult.Failure) return decision
        if (!valid(coordinate)) return failure(AdapterFailure.INVALID_COORDINATE)
        return AdapterResult.Success(AlignedTerrainPoint(grid.sample(coordinate.first, coordinate.second),
            coordinate, (decision as AdapterResult.Success).value))
    }

    private fun valid(p: SourceCoordinate) = p.first.isFinite() && p.second.isFinite() &&
        p.first in -180.0..180.0 && p.second in -90.0..90.0 && (p.height == null || p.height.isFinite())

    private fun align(source: SourceIdentity, context: PolicyContext, policy: HorizontalPolicy,
                      purpose: TerrainPurpose): AdapterResult<AlignmentRecord> {
        if (source.axes != CoordinateAxes.LONGITUDE_LATITUDE || source.units != CoordinateUnits.DEGREES ||
            source.kind == SourceKind.UNKNOWN || source.frameEvidence == null)
            return failure(AdapterFailure.INVALID_SOURCE)
        val sameFrame = source.frame == SourceFrame.VERIFIED_NZGD2000 &&
            source.kind == SourceKind.DOCUMENTED_GEOMETRY
        val allowed = when (source.frame) {
            SourceFrame.WGS84_EPSG4326 -> source.kind in setOf(SourceKind.DOC_OUT_SR_4326, SourceKind.OSM,
                SourceKind.MAP_SELECTION, SourceKind.GNSS, SourceKind.DOCUMENTED_GEOMETRY)
            SourceFrame.APP_WGS84_CONVENTION -> source.kind == SourceKind.MAP_SELECTION || source.kind == SourceKind.GNSS
            else -> sameFrame
        }
        if (!allowed) return failure(AdapterFailure.INVALID_SOURCE)
        if (sameFrame) return AdapterResult.Success(record(source, context, purpose, false))
        if (policy !is HorizontalPolicy.ApproximateHorizontalAlignment || !policy.acceptUnquantifiedAlignment)
            return failure(AdapterFailure.DATUM_POLICY_REQUIRED)
        if (policy.policyId != AnchorageAlignmentPolicy.ID || context.version != AnchorageAlignmentPolicy.VERSION)
            return failure(AdapterFailure.POLICY_VERSION)
        if (policy.purpose != purpose) return failure(AdapterFailure.PURPOSE_MISMATCH)
        if (context.revoked) return failure(AdapterFailure.POLICY_REVOKED)
        if (context.aucklandDate < AnchorageAlignmentPolicy.EVIDENCE_REVIEWED ||
            context.aucklandDate >= AnchorageAlignmentPolicy.HORIZON_EXCLUSIVE) return failure(AdapterFailure.POLICY_DATE)
        source.epoch?.let {
            if (it.decimalYear < 2000 || it.decimalYear >= 2040) return failure(AdapterFailure.COORDINATE_EPOCH)
        }
        return AdapterResult.Success(record(source, context, purpose, true))
    }

    private fun record(source: SourceIdentity, context: PolicyContext, purpose: TerrainPurpose, approximate: Boolean) =
        AlignmentRecord(
            if (approximate) AlignmentOperation.IDENTITY_DISPLAY_ASSUMPTION else AlignmentOperation.VERIFIED_SAME_FRAME,
            if (approximate) AnchorageAlignmentPolicy.ID else "documented-nzgd2000-same-frame-v1",
            if (approximate) AnchorageAlignmentPolicy.VERSION else 1, purpose, context, source, grid.spec, grid.provenance,
            approximationHorizonExclusive = if (approximate) AnchorageAlignmentPolicy.HORIZON_EXCLUSIVE else null,
        )

    private fun failure(reason: AdapterFailure) = AdapterResult.Failure(reason)
}
