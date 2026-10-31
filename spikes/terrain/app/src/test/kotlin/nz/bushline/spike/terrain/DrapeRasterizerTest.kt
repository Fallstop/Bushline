package nz.bushline.spike.terrain

import nz.bushline.spike.terrain.scene.DrapeRasterizer
import nz.bushline.spike.terrain.fixture.SyntheticRidgeFixture as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrapeRasterizerTest {
    private val grid = F.build()
    private val size = 201
    private val pixels = DrapeRasterizer.rasterize(grid, size, size)
    private val nodata = setOf(DrapeRasterizer.NODATA_A, DrapeRasterizer.NODATA_B)

    @Test
    fun nodataPixelsAreExactlyCellsWithoutElevation() {
        for (y in 0 until size) for (x in 0 until size) {
            val lat = grid.maxLatitude - y * grid.deltaLatitude / (size - 1)
            val lon = grid.minLongitude + x * grid.deltaLongitude / (size - 1)
            val missing = grid.sample(lat, lon) == null
            assertEquals("pixel $x,$y", missing, pixels[y * size + x] in nodata)
        }
    }

    @Test
    fun firstRowIsNorthEdge() {
        // The interior hole sits in the northern half (rows 120..150 of 200 from the south).
        val holeRowFromTop = size - 1 - 135
        val holeRowFromBottom = 135
        assertTrue(pixels[holeRowFromTop * size + 60] in nodata)
        assertTrue(pixels[holeRowFromBottom * size + 60] !in nodata)
    }
}
