package nz.bushline.app.elevation

import kotlinx.serialization.json.*
import nz.bushline.shared.elevation.*
import nz.bushline.shared.elevationpolicy.*
import org.junit.Assert.*
import org.junit.Test

class RealTerrainAdapterTest {
    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/elevation/$name"))
    private val grid = CanonicalTerrainLoader.loadGrid(resource("manifest.json")) { resource(it.objectName) }
    private val adapter = TerrainAdapter(grid)
    private val source = SourceIdentity(SourceKind.OSM, "osm/way/test", "reviewed-fixture", "part-1",
        SourceFrame.WGS84_EPSG4326, "OSM longitude/latitude convention")
    private val context = PolicyContext(PolicyDate(2026, 11, 1), 1, false, "release-1")
    private val policy = HorizontalPolicy.ApproximateHorizontalAlignment(AnchorageAlignmentPolicy.ID,
        TerrainPurpose.HIKING_TERRAIN_PROFILE, true)
    private fun point(p: SourceCoordinate): AlignedTerrainPoint {
        val result = adapter.point(source, p, context, policy.copy(purpose = TerrainPurpose.HIKING_TERRAIN_POINT))
        assertTrue(result is AdapterResult.Success)
        return (result as AdapterResult.Success).value
    }
    private fun profile(coordinates: List<SourceCoordinate>): AlignedTerrainProfile {
        val result = adapter.profile(source, coordinates, context, policy, ProfileSampling(20_000.0))
        assertTrue(result is AdapterResult.Success)
        return (result as AdapterResult.Success).value
    }
    private fun coordinate(col: Int, row: Int) = SourceCoordinate(
        grid.spec.west + col * (grid.spec.east - grid.spec.west) / 500,
        grid.spec.south + row * (grid.spec.north - grid.spec.south) / 500,
    )
    @Test fun reviewedGoldenQueriesMatchThroughExplicitPolicy() {
        val golden = Json.parseToJsonElement(resource("anchorage-golden.json").bufferedReader().use { it.readText() }).jsonObject
        var known = 0
        var missing = 0
        var negative = 0
        for (patch in golden.getValue("patches").jsonArray) {
            val obj = patch.jsonObject
            val bounds = obj.getValue("bounds").jsonArray.map { it.jsonPrimitive.double }
            for (sample in obj.getValue("samples").jsonArray) {
                val values = sample.jsonArray
                val p = SourceCoordinate(values[0].jsonPrimitive.double, values[1].jsonPrimitive.double)
                // Patch-exterior nulls describe the extract's bounds, not the full grid's mask.
                if (p.first !in bounds[0]..bounds[2] || p.second !in bounds[1]..bounds[3]) continue
                val result = point(p)
                assertEquals(p, result.sourceCoordinate)
                assertNull(result.alignment.source.epoch)
                if (values[2] == JsonNull) { assertNull(result.elevationMetres); missing++ }
                else {
                    val expected = values[2].jsonPrimitive.double
                    assertEquals(expected, result.elevationMetres!!, 1e-7)
                    known++
                    if (expected < 0) negative++
                }
            }
        }
        assertTrue(known > 100 && missing > 100 && negative > 0)
    }
    @Test fun realNegativeZeroAndMaskedPostsNeverUseSourceAltitude() {
        var negative: SourceCoordinate? = null
        var zero: SourceCoordinate? = null
        var gap: SourceCoordinate? = null
        for (row in 0..500) for (col in 0..500) {
            val p = coordinate(col, row)
            val height = grid.sample(p.first, p.second)
            if (height == null) gap = p
            else if (height < 0) negative = p
            else if (height == 0.0) zero = p
        }
        assertNotNull(negative); assertNotNull(zero); assertNotNull(gap)
        assertTrue(point(negative!!.copy(height = 1000.0)).elevationMetres!! < 0)
        assertEquals(0.0, point(zero!!.copy(height = 1000.0)).elevationMetres!!, 0.0)
        assertNull(point(gap!!.copy(height = 1000.0)).elevationMetres)
        val result = profile(listOf(gap))
        assertTrue(result.profile.climb is ProfileClimb.Partial)
        assertFalse(result.profile.coverage.complete)
    }
    @Test fun realCoastalHoleBetweenValidEndpointsRemainsGapInBothDirections() {
        // Canonical posts on opposite sides of a coastal indentation (column, south-first row).
        val endpoints = listOf(coordinate(193, 24), coordinate(216, 386))
        val a = endpoints.first()
        val b = endpoints.last()
        assertNull(point(SourceCoordinate(a.first + (b.first - a.first) * 0.2,
            a.second + (b.second - a.second) * 0.2)).elevationMetres)
        for (route in listOf(endpoints, endpoints.reversed())) {
            val result = profile(route)
            val samples = result.profile.samples
            assertEquals(2, samples.size)
            assertTrue(samples.all { it.elevationMetres != null })
            assertFalse(samples.last().supportedFromPrevious)
            assertFalse(result.profile.coverage.complete)
            assertTrue(result.profile.climb is ProfileClimb.Partial)
            assertNull(result.elevationAt(result.profile.lengthMetres / 2))
            assertEquals(samples.first().elevationMetres, result.elevationAt(0.0))
            assertEquals(0.0, result.profile.coverage.supportedDistanceMetres, 0.0)
            assertEquals(route, result.sourceCoordinates)
        }
    }
}
