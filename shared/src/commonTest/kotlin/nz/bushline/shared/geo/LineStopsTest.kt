package nz.bushline.shared.geo

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LineStopsTest {
    private fun find(lines: List<List<LatLon>>, points: List<LatLon>, radius: Double = 400.0) =
        LineStops(points) { it }.along(lines, radius)

    @Test fun middleOfEdgeGapsAndReturns() {
        val line = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.5))
        val other = listOf(LatLon(-41.0, 173.9), LatLon(-41.1, 173.9))
        val hut = LatLon(-41.001, 173.25)
        val camp = LatLon(-41.01, 173.9)
        val gap = LatLon(-41.0, 173.7)
        val start = line.first()
        val approach = find(listOf(line + start, other), listOf(camp, gap, hut, start))
        assertEquals(listOf(start, hut, camp), approach.map { it.place })
        assertEquals(0, approach[1].piece)
        assertEquals(Geodesy.distance(line[0], line[1]) / 2.0, approach[1].along, 1e-6)
        assertEquals(111.195, approach[1].offset, .01)
        assertEquals(1, approach[2].piece)
        assertEquals(1111.95, approach[2].along, .01)
        assertTrue(find(listOf(emptyList(), listOf(start)), listOf(start)).isEmpty())
        assertEquals(0.0, find(listOf(listOf(start, start)), listOf(start), 0.0).single().along)
    }

    @Test fun dateLineAndWrappedBox() {
        val track = listOf(LatLon(-44.0, 179.98), LatLon(-44.0, -179.99))
        val hut = LatLon(-44.0, -180.0)
        val camp = LatLon(-44.0, -179.999)
        val stop = find(listOf(track), listOf(hut, LatLon(-44.0, 0.0))).single()
        assertEquals(2.0 / 3.0, stop.along / Geodesy.distance(track.first(), track.last()), 1e-9)
        assertEquals(0.0, stop.offset, 1e-6)
        assertEquals(camp, find(listOf(track.take(1) + LatLon(-44.0, 179.999)), listOf(camp)).single().place)
    }

    @Test fun blockSearchMatchesAllSegments() {
        val random = Random(517)
        repeat(64) { trial ->
            val centre = LatLon(random.nextDouble(-49.0, -34.0), if (trial % 4 == 0) 180.0 else 172.0)
            fun nearby() = LatLon(centre.lat + random.nextDouble(-.03, .03),
                Geodesy.longitudeDelta(0.0, centre.lon + random.nextDouble(-.2, .2)))
            val lines = List(3) { List(random.nextInt(1, 100)) { nearby() } }
            val places = List(30) { nearby() }
            val limit = random.nextDouble(1.0, 400.0)
            val found = find(lines, places, limit)
            for (place in places) {
                var best = Double.POSITIVE_INFINITY
                var part = -1
                lines.forEachIndexed { i, line -> line.zipWithNext { a, b ->
                    val d = Geodesy.distanceToSegment(place, a, b)
                    if (d < best) { best = d; part = i }
                } }
                val match = found.singleOrNull { it.place == place }
                assertEquals(best <= limit, match != null)
                if (match != null) {
                    assertEquals(part, match.piece)
                    assertTrue(abs(match.offset - best) < 1e-6)
                }
            }
            assertTrue(found.zipWithNext().all { (a, b) -> a.piece < b.piece || a.piece == b.piece && a.along <= b.along })
        }
    }
}
