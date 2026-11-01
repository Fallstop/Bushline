package nz.bushline.shared.geo

/** Measurements over one line, or several independent parts that are never joined. */
object Polyline {
    fun length(points: List<LatLon>): Double =
        points.zipWithNext().sumOf { (a, b) -> Geodesy.distance(a, b) }

    fun partsLength(parts: List<List<LatLon>>): Double = parts.sumOf { length(it) }

    /** Running distance in metres at each vertex, starting at 0. */
    fun cumulative(points: List<LatLon>): DoubleArray {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) out[i] = out[i - 1] + Geodesy.distance(points[i - 1], points[i])
        return out
    }

    fun distanceTo(p: LatLon, points: List<LatLon>): Double = when (points.size) {
        0 -> Double.POSITIVE_INFINITY
        1 -> Geodesy.distance(p, points[0])
        else -> points.zipWithNext().minOf { (a, b) -> Geodesy.distanceToSegment(p, a, b) }
    }

    fun distanceToParts(p: LatLon, parts: List<List<LatLon>>): Double =
        parts.minOfOrNull { distanceTo(p, it) } ?: Double.POSITIVE_INFINITY
}
