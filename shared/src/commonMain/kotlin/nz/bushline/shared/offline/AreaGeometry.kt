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

/** Absolute shoelace area. */
internal fun area(ring: List<Merc>): Double =
    abs(ring.indices.sumOf { i -> val a = ring[i]; val b = ring[(i + 1) % ring.size]; a.x * b.y - b.x * a.y }) / 2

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

/** Size facts about a selection ring, for labels. */
data class RingSize(val widthKm: Double, val heightKm: Double, val areaKm2: Double)

object AreaGeometry {
    fun size(ring: List<Point>): RingSize {
        val m = ring.map(::merc)
        val lat = ring.sumOf { it.lat } / ring.size
        // Ground metres per Mercator unit at the ring's mean latitude; exact enough for a label.
        val scale = 2 * PI * Geodesy.EARTH_RADIUS_M * cos(lat * PI / 180)
        val w = ring.maxOf { it.lon } - ring.minOf { it.lon }
        val h = ring.maxOf { it.lat } - ring.minOf { it.lat }
        val mid = LatLon(lat, ring.sumOf { it.lon } / ring.size)
        return RingSize(
            Geodesy.distance(LatLon(mid.lat, mid.lon - w / 2), LatLon(mid.lat, mid.lon + w / 2)) / 1000,
            Geodesy.distance(LatLon(mid.lat - h / 2, mid.lon), LatLon(mid.lat + h / 2, mid.lon)) / 1000,
            area(m) * scale * scale / 1e6,
        )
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

    /** A closed GeoJSON LineString feature for an outline layer. */
    fun outlineFeature(ring: List<Point>, id: String): String {
        val coords = (ring + ring.first()).joinToString(",") { "[${it.lon},${it.lat}]" }
        return """{"type":"Feature","properties":{"id":"${id.replace("\"", "")}"},"geometry":{"type":"LineString","coordinates":[$coords]}}"""
    }

    fun label(s: RingSize): String {
        fun km(v: Double) = if (v < 10) ((v * 10).roundToInt() / 10.0).toString() else v.roundToInt().toString()
        return "${km(s.widthKm)} × ${km(s.heightKm)} km"
    }
}
