package nz.bushline.shared.tileapi

import nz.bushline.shared.offline.area
import nz.bushline.shared.offline.clip
import nz.bushline.shared.offline.merc
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectionTest {
    @Test fun boundaryContactIncludesCellsOnBothSides() {
        val northWest = Selection(AreaPlanner.bounds(Bounds(-10.0, 0.0, 0.0, 10.0)))
        for (y in 1..2) for (x in 1..2) assertTrue(northWest.intersects(2, x, y))
        assertFalse(northWest.intersects(2, 0, 1))
        assertFalse(northWest.intersects(2, 1, 3))
        val narrow = Selection(listOf(Point(-120.0, 10.0), Point(98.0, 20.0), Point(98.0, 21.0)))
        assertTrue(narrow.intersects(4, 8, 7)) // both endpoints are outside
        assertTrue(Selection(AreaPlanner.bounds(Bounds(-90.0, -60.0, 90.0, 60.0))).intersects(5, 16, 16))
    }

    @Test fun agreeWithClippingOnConcaveOutlinesAtDifferentZooms() {
        val rng = Random(504)
        for (n in listOf(3, 4, 11, 34, 130, 322)) repeat(4) {
            val cx = rng.nextDouble(160.0, 175.0)
            val cy = rng.nextDouble(-47.0, -34.0)
            val start = rng.nextDouble() * 2 * PI
            val ring = List(n) { i ->
                val theta = start + 2 * PI * i / n
                val r = rng.nextDouble(0.1, 0.8)
                Point(cx + r * cos(theta), cy + r * sin(theta))
            }
            val select = Selection(ring)
            val projected = ring.map(::merc)
            for (zoom in listOf(7, 9, 11)) {
                val side = (1 shl zoom).toDouble()
                val x0 = (projected.minOf { it.x } * side).toInt() - 1
                val x1 = (projected.maxOf { it.x } * side).toInt() + 1
                val y0 = (projected.minOf { it.y } * side).toInt() - 1
                val y1 = (projected.maxOf { it.y } * side).toInt() + 1
                for (x in x0..x1) for (y in y0..y1) {
                    val part = clip(projected, x / side, y / side, (x + 1) / side, (y + 1) / side)
                    // Clipping concavities can leave two identical edges with zero area.
                    // The random inputs have no exact contacts. Those are exercised above.
                    assertEquals(area(part) > 0, select.intersects(zoom, x, y), "n=$n $zoom/$x/$y")
                }
            }
        }
    }
}
