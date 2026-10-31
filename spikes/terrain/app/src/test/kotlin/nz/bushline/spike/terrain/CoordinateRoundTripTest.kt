package nz.bushline.spike.terrain

import earth.worldwind.geom.Angle.Companion.fromDegrees
import earth.worldwind.geom.Position
import earth.worldwind.geom.Vec3
import earth.worldwind.globe.Globe
import nz.bushline.spike.terrain.elevation.NoGeoid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Geographic <-> Cartesian round trips through WorldWind's WGS84 projection. Coordinates are only test locations,
 * not data: fixture centre, a mainland-NZ-latitude point, and both sides of the antimeridian.
 */
class CoordinateRoundTripTest {
    private val locations = listOf(
        -45.0 to -150.0,
        -41.29 to 174.78,
        -43.95 to -176.56,
        -44.0 to 179.99999,
        -44.0 to -179.99999,
    )
    private val heights = listOf(-50.0, 0.0, 1900.0, 3754.0)

    /** WGS84 ECEF from the standard closed form, permuted to WorldWind's (y, z, x) axis order. */
    private fun referenceCartesian(latDeg: Double, lonDeg: Double, h: Double): Vec3 {
        val a = 6378137.0
        val e2 = 6.69437999014E-3
        val lat = Math.toRadians(latDeg); val lon = Math.toRadians(lonDeg)
        val n = a / sqrt(1 - e2 * sin(lat) * sin(lat))
        val x = (n + h) * cos(lat) * cos(lon)
        val y = (n + h) * cos(lat) * sin(lon)
        val z = (n * (1 - e2) + h) * sin(lat)
        return Vec3(y, z, x)
    }

    @Test
    fun cartesianMatchesClosedFormWgs84WithinOneMillimetre() {
        val globe = Globe(geoid = NoGeoid)
        for ((lat, lon) in locations) for (h in heights) {
            val actual = globe.geographicToCartesian(fromDegrees(lat), fromDegrees(lon), h, Vec3())
            val expected = referenceCartesian(lat, lon, h)
            assertEquals(0.0, actual.distanceTo(expected), 1e-3)
        }
    }

    /**
     * WorldWind's inverse projection is approximate: measured worst case at these points is ~3 mm.
     * Budget is 1 cm horizontal and 1 cm vertical, far below one 40-55 m fixture post.
     */
    @Test
    fun roundTripFitsCentimetreBudgetAndPreservesLongitudeSide() {
        var worstHorizontalM = 0.0
        var worstVerticalM = 0.0
        for (ve in listOf(1.0, 3.0)) {
            val globe = Globe(geoid = NoGeoid).apply { verticalExaggeration = ve }
            for ((lat, lon) in locations) for (h in heights) {
                val p = globe.geographicToCartesian(fromDegrees(lat), fromDegrees(lon), h, Vec3())
                val back = globe.cartesianToGeographic(p.x, p.y, p.z, Position())
                val dLat = abs(lat - back.latitude.inDegrees) * 111_132.0
                val dLonDeg = abs(lon - back.longitude.inDegrees).let { minOf(it, 360 - it) }
                val dLon = dLonDeg * 111_320.0 * cos(Math.toRadians(lat))
                assertEquals("longitude side flipped at $lon", lon > 0, back.longitude.inDegrees > 0)
                worstHorizontalM = maxOf(worstHorizontalM, sqrt(dLat * dLat + dLon * dLon))
                // cartesianToGeographic divides out exaggeration, so persisted heights are true-scale.
                worstVerticalM = maxOf(worstVerticalM, abs(h - back.altitude))
            }
        }
        println("round-trip worst horizontal=%.6f m vertical=%.6f m".format(worstHorizontalM, worstVerticalM))
        assertTrue(worstHorizontalM < 0.01)
        assertTrue(worstVerticalM < 0.01)
    }

    @Test
    fun exaggerationScalesDisplayOnly() {
        val flat = Globe(geoid = NoGeoid)
        val tall = Globe(geoid = NoGeoid).apply { verticalExaggeration = 3.0 }
        val lat = fromDegrees(-45.0); val lon = fromDegrees(-150.0)
        val base = flat.geographicToCartesian(lat, lon, 0.0, Vec3())
        val up1 = flat.geographicToCartesian(lat, lon, 1000.0, Vec3()).distanceTo(base)
        val up3 = tall.geographicToCartesian(lat, lon, 1000.0, Vec3()).distanceTo(base)
        assertEquals(1000.0, up1, 1e-6)
        assertEquals(3000.0, up3, 1e-6)
    }
}
