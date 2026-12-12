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
        val dLon = toRadians(longitudeDelta(a.lon, b.lon))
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

    /** Signed shortest arc between two WGS84 longitudes, also precise for tiny steps. */
    fun longitudeDelta(from: Double, to: Double): Double {
        val delta = to - from
        return when {
            delta > 180 -> delta - 360
            delta < -180 -> delta + 360
            else -> delta
        }
    }

    /** Linear in the local plane, following the short arc across the date line. */
    fun interpolate(a: LatLon, b: LatLon, fraction: Double): LatLon {
        if (fraction <= 0) return LatLon(a.lat, a.lon)
        if (fraction >= 1) return LatLon(b.lat, b.lon)
        val lon = a.lon + fraction * longitudeDelta(a.lon, b.lon)
        return LatLon(a.lat + fraction * (b.lat - a.lat), longitudeDelta(0.0, lon))
    }

    private val CARDINALS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    fun cardinal(deg: Double): String = CARDINALS[(normalizeDegrees(deg) / 45.0).roundToInt() % 8]

    /**
     * Shortest distance from [p] to the segment [a]–[b], using a local equirectangular
     * projection centred on [p]; accurate at track scale, not across hundreds of kilometres.
     */
    fun distanceToSegment(p: LatLon, a: LatLon, b: LatLon): Double =
        project(p, a, b) { _, x, y -> hypot(x, y) }

    /** Reuse both the along fraction and the perpendicular without allocating a result per segment. */
    internal inline fun <T> project(p: LatLon, a: LatLon, b: LatLon, take: (Double, Double, Double) -> T): T {
        val k = cos(toRadians(p.lat))
        val ax = toRadians(longitudeDelta(p.lon, a.lon)) * k * EARTH_RADIUS_M
        val ay = toRadians(a.lat - p.lat) * EARTH_RADIUS_M
        val by = toRadians(b.lat - p.lat) * EARTH_RADIUS_M
        val vx = toRadians(longitudeDelta(a.lon, b.lon)) * k * EARTH_RADIUS_M
        val vy = by - ay
        val len2 = vx * vx + vy * vy
        val t = if (len2 == 0.0) 0.0 else (-(ax * vx + ay * vy) / len2).coerceIn(0.0, 1.0)
        return take(t, ax + vx * t, ay + vy * t)
    }
}
