package nz.bushline.shared.geo

/** Measurements over one line, or several independent parts that are never joined. */
object Polyline {
    fun length(points: List<LatLon>): Double {
        var metres = 0.0
        for (i in 1 until points.size) metres += Geodesy.distance(points[i - 1], points[i])
        return metres
    }

    fun partsLength(parts: List<List<LatLon>>): Double = parts.sumOf { length(it) }

    /** Running distance in metres at each vertex, starting at 0. */
    fun cumulative(points: List<LatLon>): DoubleArray {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) out[i] = out[i - 1] + Geodesy.distance(points[i - 1], points[i])
        return out
    }

    data class Projection(val at: LatLon, val segment: Int, val distance: Double)

    /**
     * In a local projection compare squared distances, interpolating one point and computing one
     * spherical distance per line. Projecting every segment with a full haversine is expensive on
     * long GPX traces. [segment] is the first vertex of the winning segment, including on ties.
     */
    fun project(p: LatLon, points: List<LatLon>): Projection? {
        if (points.isEmpty()) return null
        if (points.size == 1) return Projection(points[0], 0, Geodesy.distance(points[0], p))
        val k = kotlin.math.cos(Geodesy.toRadians(p.lat))
        var best = Double.POSITIVE_INFINITY
        var index = 0
        var fraction = 0.0
        var ax = Geodesy.longitudeDelta(p.lon, points[0].lon) * k
        var ay = points[0].lat - p.lat
        for (i in 1 until points.size) {
            val b = points[i]
            val bx = Geodesy.longitudeDelta(p.lon, b.lon) * k
            val by = b.lat - p.lat
            val dx = if (kotlin.math.abs(bx - ax) <= 180 * k) bx - ax
                else Geodesy.longitudeDelta(points[i-1].lon, b.lon) * k
            val dy = by - ay
            val length2 = dx * dx + dy * dy
            val t = if (length2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / length2).coerceIn(0.0, 1.0)
            val x = ax + dx * t
            val y = ay + dy * t
            val d2 = x * x + y * y
            if (d2 < best) { best = d2; index = i - 1; fraction = t }
            ax = bx
            ay = by
        }
        val a = points[index]
        val b = points[index + 1]
        val q = Geodesy.interpolate(a, b, fraction)
        return Projection(q, index, Geodesy.distance(p, q))
    }

    fun projectParts(p: LatLon, parts: List<List<LatLon>>): Projection? {
        var nearest: Projection? = null
        for (part in parts) {
            val candidate = project(p, part) ?: continue
            if (nearest == null || candidate.distance < nearest.distance) nearest = candidate
        }
        return nearest
    }

    fun distanceTo(p: LatLon, points: List<LatLon>): Double = project(p, points)?.distance ?: Double.POSITIVE_INFINITY

    fun distanceToParts(p: LatLon, parts: List<List<LatLon>>): Double =
        projectParts(p, parts)?.distance ?: Double.POSITIVE_INFINITY
}
