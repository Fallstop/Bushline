package nz.bushline.shared.offline

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.Point
import kotlin.math.*

/** Web Mercator in unit square coordinates: x east, y south, both 0..1. */
internal data class Merc(val x: Double, val y: Double)

internal fun merc(p: Point): Merc {
    val lat = p.lat.coerceIn(-85.0511287798066, 85.0511287798066) * PI / 180
    return Merc((p.lon + 180) / 360, (1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2)
}

internal fun area(ring: List<Merc>): Double {
    if (ring.size < 3) return 0.0
    // Keep the terms small for slivers at the edge of a cell, including in NZTM metres.
    val origin = ring.first()
    var twice = 0.0
    for (i in 2 until ring.size) {
        val a = ring[i - 1]
        val b = ring[i]
        twice += (a.x - origin.x) * (b.y - origin.y) - (b.x - origin.x) * (a.y - origin.y)
    }
    return abs(twice) / 2
}

/** Sutherland–Hodgman: any simple ring against an axis-aligned (convex) rectangle. */
internal fun clip(ring: List<Merc>, left: Double, top: Double, right: Double, bottom: Double): List<Merc> {
    var out = ring
    fun edge(inside: (Merc) -> Boolean, cross: (Merc, Merc) -> Merc) {
        val input = out
        if (input.isEmpty()) return
        out = buildList {
            input.indices.forEach { i ->
                val cur = input[i]; val prev = input[(i + input.size - 1) % input.size]
                if (inside(cur)) { if (!inside(prev)) add(cross(prev, cur)); add(cur) }
                else if (inside(prev)) add(cross(prev, cur))
            }
        }
    }
    fun atX(x: Double) = { a: Merc, b: Merc -> Merc(x, a.y + (b.y - a.y) * (x - a.x) / (b.x - a.x)) }
    fun atY(y: Double) = { a: Merc, b: Merc -> Merc(a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y), y) }
    edge({ it.x >= left }, atX(left))
    edge({ it.x <= right }, atX(right))
    edge({ it.y >= top }, atY(top))
    edge({ it.y <= bottom }, atY(bottom))
    return out
}

data class RingSize(val widthKm: Double, val heightKm: Double, val areaKm2: Double)

object AreaGeometry {
    fun size(ring: List<Point>): RingSize {
        val m = ring.map(::merc)
        val lat = ring.sumOf { it.lat } / ring.size
        val west = ring.minOf { it.lon }
        val east = ring.maxOf { it.lon }
        val north = ring.maxOf { it.lat }
        val south = ring.minOf { it.lat }
        return RingSize(
            Geodesy.distance(LatLon(lat, west), LatLon(lat, east)) / 1000,
            Geodesy.distance(LatLon(south, west), LatLon(north, west)) / 1000,
            surface(m) / 1e6,
        )
    }

    /**
     * Ground area in square metres bounded by the actual straight map edges.
     * In Mercator coordinates y, sin(latitude) = tanh(y). Integrate it along
     * each edge in longitude. The symmetric form of the log-cosh difference
     * keeps tiny latitude steps stable. Subtract a constant for small rings.
     */
    private fun surface(ring: List<Merc>): Double {
        if (ring.size < 3) return 0.0
        val ref = tanh((ring.first().y - 0.5) * 2 * PI)
        var total = 0.0
        var a = ring.last()
        for (b in ring) {
            val half = PI * (b.y - a.y)
            val mid = tanh(PI * (a.y + b.y - 1))
            val mean = if (abs(half) < 1e-8) mid else atanh(mid * tanh(half)) / half
            total += (b.x - a.x) * (mean - ref)
            a = b
        }
        return abs(total) * 2 * PI * Geodesy.EARTH_RADIUS_M * Geodesy.EARTH_RADIUS_M
    }

    fun centroid(ring: List<Point>): LatLon = LatLon(ring.sumOf { it.lat } / ring.size, ring.sumOf { it.lon } / ring.size)

    fun contains(ring: List<Point>, p: LatLon): Boolean {
        var yes = false
        ring.indices.forEach { i ->
            val a = ring[i]; val b = ring[(i + 1) % ring.size]
            if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) yes = !yes
        }
        return yes
    }

    fun outlineFeature(ring: List<Point>, id: String): String {
        val coords = (ring + ring.first()).joinToString(",") { "[${it.lon},${it.lat}]" }
        return """{"type":"Feature","properties":{"id":"${id.replace("\"", "")}"},"geometry":{"type":"LineString","coordinates":[$coords]}}"""
    }

    fun label(s: RingSize): String {
        if (s.widthKm < 0.1 || s.heightKm < 0.1) {
            fun metres(v: Double) = if (v < .001) "<1" else (v * 1000).roundToInt().toString()
            return "${metres(s.widthKm)} × ${metres(s.heightKm)} m"
        }
        fun km(v: Double) = if (v < 10) ((v * 10).roundToInt() / 10.0).toString() else v.roundToInt().toString()
        return "${km(s.widthKm)} × ${km(s.heightKm)} km"
    }
}
