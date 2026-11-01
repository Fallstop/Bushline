package nz.bushline.shared.geo

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Spherical approximations; adequate for hiking distances (well under 0.5% error). */
object Geodesy {
    const val EARTH_RADIUS_M = 6_371_008.8

    fun toRadians(deg: Double) = deg * PI / 180.0
    fun toDegrees(rad: Double) = rad * 180.0 / PI

    fun distance(a: LatLon, b: LatLon): Double {
        val dLat = toRadians(b.lat - a.lat)
        val dLon = toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).let { it * it } +
            cos(toRadians(a.lat)) * cos(toRadians(b.lat)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Initial great-circle bearing from [a] to [b], degrees clockwise from true north in [0, 360). */
    fun bearing(a: LatLon, b: LatLon): Double {
        val p1 = toRadians(a.lat)
        val p2 = toRadians(b.lat)
        val dl = toRadians(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return normalizeDegrees(toDegrees(atan2(y, x)))
    }

    fun normalizeDegrees(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

    private val CARDINALS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    fun cardinal(deg: Double): String = CARDINALS[(normalizeDegrees(deg) / 45.0).roundToInt() % 8]

    /**
     * Shortest distance from [p] to the segment [a]–[b], using a local equirectangular
     * projection centred on [p]; accurate at track scale, not across hundreds of kilometres.
     */
    fun distanceToSegment(p: LatLon, a: LatLon, b: LatLon): Double {
        val k = cos(toRadians(p.lat))
        val ax = toRadians(a.lon - p.lon) * k * EARTH_RADIUS_M
        val ay = toRadians(a.lat - p.lat) * EARTH_RADIUS_M
        val bx = toRadians(b.lon - p.lon) * k * EARTH_RADIUS_M
        val by = toRadians(b.lat - p.lat) * EARTH_RADIUS_M
        val vx = bx - ax
        val vy = by - ay
        val len2 = vx * vx + vy * vy
        val t = if (len2 == 0.0) 0.0 else (-(ax * vx + ay * vy) / len2).coerceIn(0.0, 1.0)
        return hypot(ax + vx * t, ay + vy * t)
    }
}
