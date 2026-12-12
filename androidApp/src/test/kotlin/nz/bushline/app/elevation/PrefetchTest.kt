package nz.bushline.app.elevation

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.Tile
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

class PrefetchTest {
    private val index = DemFixture.index()
    private val x = DemFixture.LIDAR_X * 8
    private val y = DemFixture.Y * 8
    private fun point(i: Int) = LatLon(Math.toDegrees(atan(sinh(PI * (1 - 2 * (y + .5) / 8192)))), (x + i + .5) * 360 / 8192 - 180)
    private fun tile(i: Int) = Tile(13, x + i, y)

    @Test fun firstCachefulFollowsTheLineEvenWhenASingleLegCrossesManyTiles() {
        val track = object : AbstractList<LatLon>() {
            override val size = 100_000
            override fun get(index: Int) = when (index) {
                0 -> point(0)
                1 -> point(14)
                else -> error("read past cache limit")
            }
        }
        assertEquals((0..4).map(::tile), prefetchTiles(listOf(track), index, 5))
        assertEquals(emptyList<Tile>(), prefetchTiles(listOf(track), index, 0))
    }

    @Test fun noDuplicatesOrInventedBridgesAcrossBreaksAndMissingCells() {
        val parts = listOf(listOf(point(-1), point(0), point(1), point(0)), listOf(point(15), point(14), point(16)))
        assertEquals(listOf(0, 1, 15, 14).map(::tile), prefetchTiles(parts, index, 16))
    }
}
