package nz.bushline.spike.terrain

import earth.worldwind.geom.Angle.Companion.fromDegrees
import earth.worldwind.geom.Sector
import earth.worldwind.globe.Globe
import earth.worldwind.globe.elevation.coverage.ElevationCoverage.Companion.MISSING_DATA
import nz.bushline.spike.terrain.elevation.LocalGridElevationCoverage
import nz.bushline.spike.terrain.elevation.NoGeoid
import nz.bushline.spike.terrain.elevation.UnsupportedVerticalReferenceException
import nz.bushline.spike.terrain.elevation.VerticalReference
import nz.bushline.spike.terrain.elevation.geoidFor
import nz.bushline.spike.terrain.fixture.SyntheticRidgeFixture as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ElevationConventionTest {
    private val grid = F.build()
    private val coverage = LocalGridElevationCoverage(grid)

    private fun globe() = Globe(geoid = geoidFor(grid.provenance)).apply { elevationModel.addCoverage(coverage) }

    @Test
    fun ellipsoidalHeightsSelectNoGeoid() {
        assertSame(NoGeoid, geoidFor(grid.provenance))
        for (lat in listOf(-89.0, -45.0, 0.0, 60.0)) for (lon in listOf(-180.0, -150.0, 0.0, 174.0)) {
            assertEquals(0f, NoGeoid.getOffset(fromDegrees(lat), fromDegrees(lon)), 0f)
        }
    }

    @Test
    fun unknownOrOrthometricDatumFailsClosed() {
        assertThrows(UnsupportedVerticalReferenceException::class.java) {
            geoidFor(grid.provenance.copy(verticalReference = VerticalReference.Unknown))
        }
        assertThrows(UnsupportedVerticalReferenceException::class.java) {
            geoidFor(grid.provenance.copy(verticalReference = VerticalReference.Orthometric("example-datum", null)))
        }
    }

    @Test
    fun globeElevationEqualsDemWithNoOffset() {
        val globe = globe()
        assertEquals(1900.0, globe.getElevation(fromDegrees(F.CENTER_LAT), fromDegrees(F.CENTER_LON)), 0.0)
        val lat = grid.postLatitude(40); val lon = grid.postLongitude(170)
        assertEquals(grid.post(40, 170).toDouble(), globe.getElevation(fromDegrees(lat), fromDegrees(lon)), 0.0)
    }

    @Test
    fun coverageReportsMissingInsteadOfZero() {
        val hole = coverage.getElevation(fromDegrees(F.HOLE_PROBE.latitude), fromDegrees(F.HOLE_PROBE.longitude), false)
        assertEquals(MISSING_DATA, hole, 0f)
        assertEquals(MISSING_DATA, coverage.getElevation(fromDegrees(0.0), fromDegrees(0.0), false), 0f)
    }

    @Test
    fun gridRequestLeavesMissingCellsUntouched() {
        val sentinel = -12345f
        val sector = Sector.fromDegrees(grid.minLatitude, grid.minLongitude, grid.deltaLatitude, grid.deltaLongitude)
        val result = FloatArray(grid.rows * grid.columns) { sentinel }
        coverage.getElevationGrid(sector, grid.columns, grid.rows, result)
        for (r in 0 until grid.rows) for (c in 0 until grid.columns) {
            val h = result[r * grid.columns + c]
            val post = grid.post(r, c)
            if (post.isNaN()) assertEquals(sentinel, h, 0f) else assertEquals(post, h, 1e-3f)
        }
    }

    @Test
    fun limitsCoverValidHeightsOnly() {
        val sector = Sector.fromDegrees(grid.minLatitude, grid.minLongitude, grid.deltaLatitude, grid.deltaLongitude)
        val limits = floatArrayOf(Float.MAX_VALUE, -Float.MAX_VALUE)
        coverage.getElevationLimits(sector, limits)
        val (lo, hi) = grid.validRange!!
        assertEquals(lo, limits[0], 0f)
        assertEquals(hi, limits[1], 0f)
        assertEquals(1900f, hi, 0f)
    }
}
