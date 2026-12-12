package nz.bushline.shared.geo

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/** A place's closest approach on the given piece, in metres from that piece's first vertex. */
data class LineStop<T>(val place: T, val piece: Int, val along: Double, val offset: Double)

/**
 * One latitude index for the points in a map release. For each block of a walk, only project places
 * in its expanded box. No index of the route is needed, even on very long recordings. A second pass
 * measures only as far as the last stop in each piece. Gaps are never segments or part of a distance.
 */
class LineStops<T>(places: List<T>, private val at: (T) -> LatLon) {
    private val points = places.sortedBy { at(it).lat }

    private class Hit<T>(val place: T, var piece: Int, var edge: Int, var t: Double, var square: Double)

    private fun lowerBound(latitude: Double): Int {
        var low = 0
        var high = points.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (at(points[mid]).lat < latitude) low = mid + 1 else high = mid
        }
        return low
    }

    fun along(lines: List<List<LatLon>>, withinMetres: Double): List<LineStop<T>> {
        require(withinMetres.isFinite() && withinMetres >= 0.0)
        if (points.isEmpty() || lines.isEmpty()) return emptyList()
        val pad = Geodesy.toDegrees(withinMetres / Geodesy.EARTH_RADIUS_M)
        val limit = withinMetres * withinMetres
        val hits = HashMap<Int, Hit<T>>()
        for ((piece, line) in lines.withIndex()) {
            var start = 0
            while (start < line.lastIndex) {
                val end = minOf(start + 32, line.lastIndex)
                var south = line[start].lat
                var north = south
                var west = line[start].lon
                var east = west
                for (i in start + 1..end) {
                    val p = line[i]
                    south = minOf(south, p.lat)
                    north = maxOf(north, p.lat)
                    west = minOf(west, p.lon)
                    east = maxOf(east, p.lon)
                }
                var index = lowerBound(south - pad)
                while (index < points.size) {
                    val key = index++
                    val place = points[key]
                    val p = at(place)
                    if (p.lat > north + pad) break
                    // A box across the date line may reject by latitude only.
                    if (east - west <= 180.0 && (p.lon < west || p.lon > east)) {
                        val dx = minOf(abs(Geodesy.longitudeDelta(west, p.lon)), abs(Geodesy.longitudeDelta(east, p.lon)))
                        if (dx * cos(Geodesy.toRadians(p.lat)) > pad) continue
                    }
                    val hit = hits[key]
                    var best = hit?.square ?: Double.POSITIVE_INFINITY
                    var edge = -1
                    var t = 0.0
                    for (i in start until end) {
                        Geodesy.project(p, line[i], line[i + 1]) { fraction, x, y ->
                            val squared = x * x + y * y
                            if (squared <= limit && squared < best) {
                                best = squared
                                t = fraction
                                edge = i
                            }
                        }
                    }
                    if (edge < 0) continue
                    if (hit == null) hits[key] = Hit(place, piece, edge, t, best)
                    else {
                        hit.piece = piece
                        hit.edge = edge
                        hit.t = t
                        hit.square = best
                    }
                }
                start = end
            }
        }
        if (hits.isEmpty()) return emptyList()
        val ordered = hits.values.sortedWith(compareBy({ it.piece }, { it.edge }, { it.t }, { it.square }))
        var current = -1
        var edge = 0
        var before = 0.0
        return ordered.map { hit ->
            if (hit.piece != current) {
                edge = 0
                before = 0.0
                current = hit.piece
            }
            val line = lines[current]
            while (edge < hit.edge) {
                before += Geodesy.distance(line[edge], line[edge + 1])
                edge++
            }
            val along = before + hit.t * Geodesy.distance(line[edge], line[edge + 1])
            LineStop(hit.place, current, along, sqrt(hit.square))
        }
    }
}
