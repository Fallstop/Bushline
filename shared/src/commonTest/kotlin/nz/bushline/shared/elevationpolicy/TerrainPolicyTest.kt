package nz.bushline.shared.elevationpolicy

import nz.bushline.shared.elevation.*
import kotlin.test.*

class TerrainPolicyTest {
    // Synthetic bytes are confined to policy tests; production callers must use the verified loader.
    private val adapter = TerrainAdapter(ElevationGrid(AnchorageTerrain.spec, AnchorageTerrain.provenance,
        ByteArray(AnchorageTerrain.DECODED_HEIGHT_BYTES), ByteArray(AnchorageTerrain.DECODED_MASK_BYTES).apply {
            repeat(AnchorageTerrain.VALID_POSTS) { i -> this[i / 8] = (this[i / 8].toInt() or (1 shl (i % 8))).toByte() }
        }))
    private val source = SourceIdentity(SourceKind.DOC_OUT_SR_4326, "doc/123", "r1", "part-2",
        SourceFrame.WGS84_EPSG4326, "DOC outSR=4326", acquisitionTime = "2026-11-01")
    private val context = PolicyContext(PolicyDate(2026, 11, 1), 1, false, "release-1")
    private val points = listOf(SourceCoordinate(173.01, -41.01, 999.0), SourceCoordinate(173.02, -41.01))
    private val policy = HorizontalPolicy.ApproximateHorizontalAlignment(AnchorageAlignmentPolicy.ID,
        TerrainPurpose.HIKING_TERRAIN_PROFILE, true)
    private fun result(s: SourceIdentity = source, c: PolicyContext = context,
                       p: HorizontalPolicy = policy, geometry: List<SourceCoordinate> = points) =
        adapter.profile(s, geometry, c, p)
    private fun failure(reason: AdapterFailure, result: AdapterResult<*>) =
        assertEquals(AdapterResult.Failure(reason), result)
    private fun success(result: AdapterResult<AlignedTerrainProfile>) =
        assertIs<AdapterResult.Success<AlignedTerrainProfile>>(result).value

    @Test fun defaultRequiresPolicyAndSpecificOptIn() {
        failure(AdapterFailure.DATUM_POLICY_REQUIRED, adapter.profile(source, points, context))
        failure(AdapterFailure.DATUM_POLICY_REQUIRED, result(p = policy.copy(acceptUnquantifiedAlignment = false)))
        failure(AdapterFailure.POLICY_VERSION, result(p = policy.copy(policyId = "allow-anything")))
        failure(AdapterFailure.PURPOSE_MISMATCH, result(p = policy.copy(purpose = TerrainPurpose.HIKING_TERRAIN_POINT)))
    }
    @Test fun unknownsAndIndependentDatesSurviveWithoutInferredEpoch() {
        val r = success(result())
        assertNull(r.alignment.source.epoch)
        assertNull(r.alignment.source.realisation)
        assertNull(r.alignment.source.heightReference)
        assertEquals("2026-11-01", r.alignment.source.acquisitionTime)
        assertEquals(AlignmentOperation.IDENTITY_DISPLAY_ASSUMPTION, r.alignment.operation)
        assertEquals(PolicyDate(2040, 1, 1), r.alignment.approximationHorizonExclusive)
        assertEquals(AnchorageTerrain.provenance, r.alignment.terrain)
        assertEquals(0.0, r.profile.samples.first().elevationMetres)
    }
    @Test fun geometryIdentityAndDirectionAreDefensivelyRetained() {
        val original = points.toMutableList()
        val s = source.copy(direction = PartDirection.REVERSED)
        val r = success(result(s = s, geometry = original))
        original.clear()
        assertEquals(points, r.sourceCoordinates)
        (r.sourceCoordinates as MutableList)[0] = SourceCoordinate(0.0, 0.0)
        assertEquals(points, r.sourceCoordinates)
        assertEquals(s, r.alignment.source)
    }
    @Test fun horizonIs2040NotAnnualAndRevocationIsInjected() {
        success(result(c = context.copy(aucklandDate = PolicyDate(2027, 1, 1))))
        success(result(c = context.copy(aucklandDate = PolicyDate(2039, 12, 31))))
        failure(AdapterFailure.POLICY_DATE, result(c = context.copy(aucklandDate = PolicyDate(2040, 1, 1))))
        failure(AdapterFailure.POLICY_DATE, result(c = context.copy(aucklandDate = PolicyDate(2025, 1, 1))))
        failure(AdapterFailure.POLICY_REVOKED, result(c = context.copy(revoked = true)))
        failure(AdapterFailure.POLICY_VERSION, result(c = context.copy(version = 2)))
    }
    @Test fun knownEpochsAreRestrictedButNeverInferred() {
        for (year in listOf(1999.99, 2040.0, 2050.0)) failure(AdapterFailure.COORDINATE_EPOCH,
            result(s = source.copy(epoch = CoordinateEpoch(year, "survey", "year"))))
        for (year in listOf(2000.0, 2039.99)) {
            val epoch = CoordinateEpoch(year, "survey", "year")
            assertEquals(epoch, success(result(s = source.copy(epoch = epoch))).alignment.source.epoch)
        }
        assertFailsWith<IllegalArgumentException> { CoordinateEpoch(Double.NaN, "survey", "year") }
    }
    @Test fun exactSameFrameNeedsDocumentedIdentityButNotCoarseHorizon() {
        val exact = source.copy(kind = SourceKind.DOCUMENTED_GEOMETRY, frame = SourceFrame.VERIFIED_NZGD2000,
            frameEvidence = "survey declares EPSG:4167")
        val r = success(result(s = exact, p = HorizontalPolicy.RequireDocumentedFrame,
            c = context.copy(aucklandDate = PolicyDate(2041, 1, 1))))
        assertEquals(AlignmentOperation.VERIFIED_SAME_FRAME, r.alignment.operation)
        assertNull(r.alignment.approximationHorizonExclusive)
        failure(AdapterFailure.INVALID_SOURCE, result(s = exact.copy(frameEvidence = null)))
    }
    @Test fun rejectsUnknownProjectedHistoricalAxesAndUnits() {
        for (frame in listOf(SourceFrame.UNKNOWN, SourceFrame.PROJECTED, SourceFrame.NZGD1949))
            failure(AdapterFailure.INVALID_SOURCE, result(s = source.copy(frame = frame)))
        failure(AdapterFailure.INVALID_SOURCE, result(s = source.copy(kind = SourceKind.UNKNOWN)))
        failure(AdapterFailure.INVALID_SOURCE, result(s = source.copy(units = CoordinateUnits.METRES)))
        failure(AdapterFailure.INVALID_SOURCE, result(s = source.copy(axes = CoordinateAxes.LATITUDE_LONGITUDE)))
        failure(AdapterFailure.INVALID_SOURCE, result(s = source.copy(frame = SourceFrame.APP_WGS84_CONVENTION)))
        for (kind in listOf(SourceKind.MAP_SELECTION, SourceKind.GNSS))
            success(result(s = source.copy(kind = kind, frame = SourceFrame.APP_WGS84_CONVENTION)))
    }
    @Test fun exactEdgesAcceptedAndAnyOutsideVertexRejectsWholePart() {
        val corners = listOf(SourceCoordinate(173.0, -41.02), SourceCoordinate(173.1, -41.02),
            SourceCoordinate(173.1, -40.92), SourceCoordinate(173.0, -40.92))
        assertEquals(corners, success(result(geometry = corners)).sourceCoordinates)
        for (outside in listOf(SourceCoordinate(172.999999, -41.0), SourceCoordinate(173.100001, -41.0),
            SourceCoordinate(173.05, -41.020001), SourceCoordinate(173.05, -40.919999)))
            failure(AdapterFailure.OUTSIDE_POLICY_AREA, result(geometry = points + outside))
    }
    @Test fun pointOutsideIsNullAndPointPurposeIsExplicit() {
        val r = adapter.point(source, SourceCoordinate(174.0, -41.0), context,
            policy.copy(purpose = TerrainPurpose.HIKING_TERRAIN_POINT))
        assertNull(assertIs<AdapterResult.Success<AlignedTerrainPoint>>(r).value.elevationMetres)
        failure(AdapterFailure.PURPOSE_MISMATCH, adapter.point(source, points.first(), context, policy))
    }
    @Test fun invalidCoordinatesAndRouteSizeFailBeforeCopies() {
        failure(AdapterFailure.INVALID_COORDINATE, result(geometry = listOf(SourceCoordinate(Double.NaN, -41.0))))
        failure(AdapterFailure.INVALID_COORDINATE, result(geometry = listOf(SourceCoordinate(-41.0, 173.0))))
        failure(AdapterFailure.ROUTE_LIMIT, result(geometry = emptyList()))
        val huge = object : AbstractList<SourceCoordinate>() {
            override val size = Int.MAX_VALUE
            override fun get(index: Int): SourceCoordinate = error("Must reject before accessing geometry")
        }
        failure(AdapterFailure.ROUTE_LIMIT, result(geometry = huge))
        failure(AdapterFailure.ROUTE_LIMIT, adapter.profile(source, points, context, policy, ProfileSampling(0.001, 2)))
    }
    @Test fun duplicateAndReversedGeometryKeepChainageSemantics() {
        val forward = success(result(geometry = points + points.last())).profile
        val reverse = success(result(geometry = points.reversed())).profile
        assertEquals(forward.lengthMetres, reverse.lengthMetres, 1e-8)
        assertEquals(forward.samples.size, reverse.samples.size)
        assertFalse(forward.samples.first().supportedFromPrevious)
    }
}
