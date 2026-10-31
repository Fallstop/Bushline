package nz.bushline.spike.terrain

import nz.bushline.spike.terrain.elevation.HeightGrid
import nz.bushline.spike.terrain.fixture.SyntheticRidgeFixture as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HeightGridTest {
    private val grid = F.build()

    @Test
    fun fixtureIsLabelledSyntheticAndOffshore() {
        assertTrue(grid.provenance.isSynthetic)
        assertTrue(grid.provenance.description.startsWith("SYNTHETIC"))
        // Open South Pacific, well away from any NZ landmass longitudes (166E..179W incl. Chathams at ~176.5W).
        assertTrue(grid.maxLongitude < -149.0)
    }

    @Test
    fun postsMatchAnalyticFunctionExactly() {
        for (r in 0 until grid.rows step 7) for (c in 0 until grid.columns step 7) {
            val h = grid.post(r, c)
            if (F.isNodataPost(r, c)) assertTrue(h.isNaN())
            else assertEquals(F.analyticHeight(grid.postLatitude(r), grid.postLongitude(c)), h, 0f)
        }
        assertEquals(F.BASE_M + F.RIDGE_M + F.SUMMIT_M, grid.post(100, 100), 0f)
        assertEquals(F.CENTER_LAT, grid.postLatitude(100), 1e-12)
        assertEquals(F.CENTER_LON, grid.postLongitude(100), 1e-12)
    }

    @Test
    fun sampleIsBilinearInsideValidCells() {
        val r = 30; val c = 150
        val lat = (grid.postLatitude(r) + grid.postLatitude(r + 1)) / 2
        val lon = (grid.postLongitude(c) + grid.postLongitude(c + 1)) / 2
        val mean = (grid.post(r, c) + grid.post(r, c + 1) + grid.post(r + 1, c) + grid.post(r + 1, c + 1)) / 4
        assertEquals(mean, grid.sample(lat, lon)!!, 1e-3f)
        assertEquals(grid.post(r, c), grid.sample(grid.postLatitude(r), grid.postLongitude(c))!!, 0f)
    }

    @Test
    fun missingDataIsNeverInterpolated() {
        assertNull(grid.sample(F.HOLE_PROBE.latitude, F.HOLE_PROBE.longitude))
        assertNull(grid.sample(F.EDGE_PROBE.latitude, F.EDGE_PROBE.longitude))
        // A cell whose south-west post is valid but whose north-east post is in the hole.
        val lat = (grid.postLatitude(119) + grid.postLatitude(120)) / 2
        val lon = (grid.postLongitude(39) + grid.postLongitude(40)) / 2
        assertNull(grid.sample(lat, lon))
        assertNull(grid.sample(grid.maxLatitude + 1e-9, -150.0))
    }

    @Test
    fun antimeridianCrossingGridIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            HeightGrid(-45.0, 179.95, 0.1, 0.1, 2, 2, FloatArray(4), F.PROVENANCE)
        }
    }
}
