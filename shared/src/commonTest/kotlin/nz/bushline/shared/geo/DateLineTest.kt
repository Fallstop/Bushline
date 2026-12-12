package nz.bushline.shared.geo

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DateLineTest {
    @Test fun projectOnShortArcWithoutAnImaginaryLineThroughGreenwich() {
        val line = listOf(LatLon(-41.0, 179.8), LatLon(-41.0, -179.8))
        for (points in listOf(line, line.reversed())) {
            val at = LatLon(-41.0, 179.97)
            val far = LatLon(-41.0, 1.0)
            val hit = Polyline.project(at, points)!!
            assertEquals(0.0, hit.distance, 0.01)
            assertEquals(179.97, hit.at.lon, 1e-9)
            assertEquals(0.0, Geodesy.distanceToSegment(at, points[0], points[1]), 0.01)
            assertTrue(Geodesy.distanceToSegment(far, points[0], points[1]) > 1_000_000)
            assertTrue(abs(Polyline.project(far, points)!!.at.lon) > 179.7)
        }
        assertEquals(0.0, Geodesy.distance(LatLon(0.0, 180.0), LatLon(0.0, -180.0)))
    }
}
