package nz.bushline.shared

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.geo.Polyline
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeometryTest {
    private fun near(expected: Double, actual: Double, tol: Double) =
        assertTrue(abs(expected - actual) <= tol, "expected $expected ± $tol, got $actual")

    @Test fun oneDegreeOfLatitudeIsAbout111Km() {
        near(111_195.0, Geodesy.distance(LatLon(-41.0, 173.0), LatLon(-40.0, 173.0)), 5.0)
    }

    @Test fun bearingsFollowCompassConvention() {
        val o = LatLon(-41.0, 173.0)
        near(0.0, Geodesy.bearing(o, LatLon(-40.9, 173.0)), 1e-6)
        near(90.0, Geodesy.bearing(o, LatLon(-41.0, 173.1)), 0.1)
        near(180.0, Geodesy.bearing(o, LatLon(-41.1, 173.0)), 1e-6)
        assertEquals("SW", Geodesy.cardinal(225.0))
        assertEquals("N", Geodesy.cardinal(359.0))
    }

    @Test fun pointToSegmentUsesPerpendicularAndEndpoints() {
        val a = LatLon(-41.0, 173.0)
        val b = LatLon(-41.0, 173.01)
        val above = LatLon(-40.999, 173.005)
        near(111.2, Geodesy.distanceToSegment(above, a, b), 0.5)
        val beyond = LatLon(-41.0, 173.02)
        near(Geodesy.distance(beyond, b), Geodesy.distanceToSegment(beyond, a, b), 0.5)
    }

    @Test fun polylinePartsAreSummedNotJoined() {
        val p1 = listOf(LatLon(-41.0, 173.0), LatLon(-40.99, 173.0))
        val p2 = listOf(LatLon(-40.95, 173.0), LatLon(-40.94, 173.0))
        near(2 * 1111.95, Polyline.partsLength(listOf(p1, p2)), 0.5)
        val cum = Polyline.cumulative(p1 + p2)
        near(Polyline.length(p1 + p2), cum.last(), 1e-6)
    }

    // References computed with PROJ (pyproj, EPSG:4326 -> EPSG:2193) on 2026-11-01.
    private val nztmRefs = listOf(
        Triple(LatLon(-39.1336, 175.6588), 1829813.514, 5665030.837),
        Triple(LatLon(-41.2865, 174.7762), 1748735.553, 5427916.479),
        Triple(LatLon(-46.0, 166.5), 1096728.103, 4885373.764),
        Triple(LatLon(-37.6, 178.5), 2085688.059, 5824316.105),
        Triple(LatLon(-41.0, 173.0), 1600000.0, 5461242.938),
    )

    @Test fun nztmForwardMatchesProjToMillimetres() {
        for ((p, e, n) in nztmRefs) {
            val g = Nztm.forward(p)
            near(e, g.easting, 0.005)
            near(n, g.northing, 0.005)
        }
    }

    @Test fun nztmInverseRoundTrips() {
        for ((p, e, n) in nztmRefs) {
            val back = Nztm.inverse(NztmPoint(e, n))
            near(p.lat, back.lat, 1e-8)
            near(p.lon, back.lon, 1e-8)
        }
    }

    @Test fun nztmInverseCrossesTheDateLine() {
        val waitangi = LatLon(-43.95, -176.56)
        val back = Nztm.inverse(Nztm.forward(waitangi))
        near(waitangi.lat, back.lat, 1e-8)
        near(waitangi.lon, back.lon, 1e-8)
    }

    @Test fun boundsContainmentAndExpansion() {
        val b = BoundingBox.of(listOf(173.0, -41.02, 173.1, -40.92))
        assertTrue(LatLon(-40.97, 173.05) in b)
        assertFalse(LatLon(-40.90, 173.05) in b)
        assertTrue(LatLon(-40.90, 173.05) in b.expandedBy(0.05))
        near(-40.97, b.center.lat, 1e-9)
    }
}
