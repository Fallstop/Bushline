package nz.bushline.shared.elevation

import kotlin.math.ceil
import kotlin.test.*

class TerrainProfileTest {
    private val a = Nzgd2000Position(173.0, -41.0)
    private val b = Nzgd2000Position(173.002, -41.0)

    @Test fun endpointsSpacingDistanceReversalAndInterpolation() {
        val grid = grid()
        val sampling = ProfileSampling(17.0)
        val forward = TerrainProfiles.generate(grid, listOf(a, b), sampling)
        val reverse = TerrainProfiles.generate(grid, listOf(b, a), sampling)
        assertTrue(forward.lengthMetres in 167.0..169.0)
        assertEquals(ceil(forward.lengthMetres / 17).toInt() + 1, forward.samples.size)
        assertEquals(a, forward.samples.first().position)
        assertEquals(b, forward.samples.last().position)
        assertEquals(forward.lengthMetres, forward.samples.last().distanceMetres)
        assertTrue(forward.samples.zipWithNext().all { (x, y) -> y.distanceMetres - x.distanceMetres <= 17.0 })
        forward.samples.zip(reverse.samples.reversed()).forEach { (x, y) ->
            assertEquals(x.elevationMetres!!, y.elevationMetres!!, 1e-7)
            assertEquals(forward.lengthMetres, x.distanceMetres + y.distanceMetres, 1e-7)
        }
        assertEquals(ProfileClimb.Complete(20.0, 0.0), forward.climb)
        assertEquals(ProfileClimb.Complete(0.0, 20.0), reverse.climb)
        assertEquals(10.0, forward.elevationAt(forward.lengthMetres / 2)!!, 1e-7)
        assertEquals(0.0, forward.elevationAt(0.0))
        assertEquals(20.0, forward.elevationAt(forward.lengthMetres))
        for (d in listOf(-1.0, forward.lengthMetres + 1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(forward.elevationAt(d))
        }
        assertEquals(1.0, forward.coverage.distanceFraction)
        assertEquals("EPSG:4167", forward.gridSpec.horizontalCrs)
        assertEquals("EPSG:7839", forward.gridSpec.verticalCrs)
        assertEquals(testProvenance, forward.provenance)
    }

    @Test fun coarseSamplingCannotHideHoleOrInventAscent() {
        val grid = grid(missing = setOf(1))
        for (route in listOf(listOf(a, b), listOf(b, a))) {
            val result = TerrainProfiles.generate(grid, route, ProfileSampling(1000.0))
            assertEquals(2, result.coverage.validSamples)
            assertFalse(result.coverage.complete)
            assertEquals(0.0, result.coverage.supportedDistanceMetres)
            assertEquals(ProfileClimb.Partial(0.0, 0.0), result.climb)
            assertNull(result.elevationAt(result.lengthMetres / 2))
            assertNotNull(result.elevationAt(0.0))
        }
    }

    @Test fun partialClimbCountsOnlySupportedIntervalsWithoutBridgingRuns() {
        val grid = grid(width = 5, values = IntArray(15) { it % 5 * 100 }, missing = setOf(2))
        val route = (0..4).map { Nzgd2000Position(173.0 + it * 0.0005, -41.0) }
        val result = TerrainProfiles.generate(grid, route, ProfileSampling(1000.0))
        assertEquals(ProfileClimb.Partial(20.0, 0.0), result.climb)
        assertEquals(4, result.coverage.validSamples)
        assertEquals(0.5, result.coverage.distanceFraction!!, 1e-7)
        assertEquals(0.0, result.minElevationMetres)
        assertEquals(40.0, result.maxElevationMetres)
    }

    @Test fun allVerticesRetainedDuplicatesCollapsedAndEmptyRejected() {
        val c = Nzgd2000Position(173.002, -40.998)
        val result = TerrainProfiles.generate(grid(), listOf(a, a, b, b, c, c), ProfileSampling(1000.0))
        assertEquals(listOf(a, b, c), result.samples.map { it.position })
        assertTrue(result.lengthMetres > 380)
        assertEquals(ProfileClimb.Complete(80.0, 0.0), result.climb)
        val single = TerrainProfiles.generate(grid(), listOf(a, a))
        assertEquals(1, single.samples.size)
        assertEquals(0.0, single.lengthMetres)
        assertNull(single.coverage.distanceFraction)
        assertEquals(ProfileClimb.Complete(0.0, 0.0), single.climb)
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), emptyList()) }
        val outside = TerrainProfiles.generate(grid(), listOf(Nzgd2000Position(172.0, -41.0)))
        assertNull(outside.elevationAt(0.0))
        assertNull(outside.minElevationMetres)
        assertEquals(ProfileClimb.Partial(0.0, 0.0), outside.climb)
    }

    @Test fun traversalHandlesGridLinesDiagonalsAndTinyMissingCorners() {
        val onlySouth = grid(missing = (3..8).toSet())
        assertTrue(TerrainProfiles.generate(onlySouth, listOf(a, b), ProfileSampling(1000.0)).coverage.complete)
        val c = Nzgd2000Position(173.002, -40.998)
        assertTrue(TerrainProfiles.generate(grid(), listOf(a, c), ProfileSampling(1000.0)).coverage.complete)
        assertFalse(TerrainProfiles.generate(grid(missing = setOf(4)), listOf(a, c), ProfileSampling(1000.0)).coverage.complete)
        val north = Nzgd2000Position(173.0, -40.998)
        assertTrue(TerrainProfiles.generate(grid(missing = setOf(1, 2, 4, 5, 7, 8)),
            listOf(north, a), ProfileSampling(1000.0)).coverage.complete)
    }

    @Test fun snappingWithinACellCannotHideAnUnsupportedInterval() {
        val cases = listOf(
            Triple(1, Nzgd2000Position(173.0000000000015, -40.999),
                Nzgd2000Position(173.0000000000012, -40.9992)),
            Triple(3, Nzgd2000Position(173.001, -40.9999999999985),
                Nzgd2000Position(173.0008, -40.9999999999988)),
        )
        for ((missing, end, interior) in cases) {
            val grid = grid(missing = setOf(missing))
            assertNotNull(grid.sample(a))
            assertNotNull(grid.sample(end))
            assertNull(grid.sample(interior))
            for (route in listOf(listOf(a, end), listOf(end, a))) {
                val profile = TerrainProfiles.generate(grid, route, ProfileSampling(1000.0))
                assertFalse(profile.coverage.complete)
                assertEquals(ProfileClimb.Partial(0.0, 0.0), profile.climb)
                assertNull(profile.elevationAt(profile.lengthMetres * 0.8))
            }
        }
    }

    @Test fun constantAxisWithinSnapToleranceKeepsGridLineSupport() {
        val grid = grid(missing = setOf(1, 2, 4, 5, 7, 8))
        val route = listOf(Nzgd2000Position(173.0000000000005, -41.0),
            Nzgd2000Position(173.0000000000005, -40.998))
        assertTrue(TerrainProfiles.generate(grid, route, ProfileSampling(1000.0)).coverage.complete)
    }

    @Test fun inputAndWorkCapsRejectRatherThanSilentlyCoarsen() {
        for (spacing in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { ProfileSampling(spacing) }
        }
        assertFailsWith<IllegalArgumentException> { ProfileSampling(maxSamples = 20_001) }
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), listOf(a, b), ProfileSampling(1.0, 2)) }
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), listOf(a, b), ProfileSampling(Double.MIN_VALUE)) }
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), List(10_001) { a }) }
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), listOf(a, Nzgd2000Position(174.0, -41.0))) }
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), listOf(Nzgd2000Position(0.0, 90.0))) }
        assertFailsWith<IllegalArgumentException> { TerrainProfiles.generate(grid(), listOf(
            Nzgd2000Position(179.999, 0.0), Nzgd2000Position(-179.999, 0.0))) }
        val budget = CoverageBudget(1)
        assertFailsWith<IllegalArgumentException> { grid().supportsSegment(a, b, budget) }
        val thinGrid = grid(width = 4096, rows = 2)
        val work = assertFailsWith<IllegalArgumentException> {
            TerrainProfiles.generate(thinGrid, List(61) { if (it % 2 == 0) a else b }, ProfileSampling(1000.0))
        }
        assertEquals("Profile coverage work cap exceeded", work.message)
        val length = assertFailsWith<IllegalArgumentException> {
            TerrainProfiles.generate(grid(), List(3001) { if (it % 2 == 0) a else b }, ProfileSampling(1000.0))
        }
        assertEquals("Route length cap exceeded", length.message)
    }
}
