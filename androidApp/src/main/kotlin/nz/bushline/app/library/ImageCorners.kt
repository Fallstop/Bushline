package nz.bushline.app.library

import nz.bushline.shared.geo.LatLon
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.tan

/**
 * The four corners are in image order (upper left first), even when the
 * camera turns. Test their winding in the same Mercator plane as MapLibre.
 * No edge may fold back through an adjacent one.
 */
internal fun validImageCorners(points: List<LatLon>): Boolean {
    if (points.size != 4 || points.any { abs(it.lat) > 85.05112878 }) return false
    if (points.maxOf { it.lon } - points.minOf { it.lon } >= 180) return false
    val y = DoubleArray(4) { -asinh(tan(Math.toRadians(points[it].lat))) }
    return points.indices.all { i ->
        val j = (i + 1) % 4
        val k = (i + 2) % 4
        val cross = (points[j].lon - points[i].lon) * (y[k] - y[i]) -
            (points[k].lon - points[i].lon) * (y[j] - y[i])
        cross > 1e-15
    }
}
