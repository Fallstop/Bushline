package nz.bushline.app.offline

import nz.bushline.app.topo.TopoNative
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.Point
import kotlin.math.abs
import kotlin.math.cos

/**
 * A compact geographic rectangle, independent of screen aspect, bearing and the keyboard. Cover the
 * entire line, including bends, with about 500 m spare on each side. A point gets a 4 km square.
 */
fun tripArea(name: String, extent: BoundingBox): AreaDraft? {
    if (extent.south < -85 || extent.north > 85 || extent.east - extent.west >= 180) return null
    val metres = if (extent.west == extent.east && extent.south == extent.north) 2_000 else 500
    val dy = metres / 110_500.0
    val dx = dy / cos(Math.toRadians(maxOf(abs(extent.north), abs(extent.south))))
    val b = BoundingBox((extent.west - dx).coerceAtLeast(-180.0), (extent.south - dy).coerceAtLeast(-85.0),
        (extent.east + dx).coerceAtMost(180.0), (extent.north + dy).coerceAtMost(85.0))
    return AreaDraft(rectangle(b), setOf(TOPO_LAYER, "osm"), name.trim().take(100), trip = b)
}

private fun rectangle(b: BoundingBox) = listOf(
    Point(b.west, b.north), Point(b.east, b.north), Point(b.east, b.south), Point(b.west, b.south),
)

fun AreaDraft.rectangleMode(on: Boolean): AreaDraft {
    val box = trip ?: return this
    return copy(ring = if (on) rectangle(box) else outline ?: return this)
}

/** A quote for the geographic envelope of a line. Keep the box if no simpler
 * alternative exists. The walking network and GPX parts never enter the area record. */
internal fun AreaDraft.around(lines: List<List<LatLon>>, prepare: (DoubleArray) -> DoubleArray? = {
    if (TopoNative.available) TopoNative.tripOutline(it) else null
}): AreaDraft {
    if (trip == null || lines.isEmpty()) return this
    val count = lines.sumOf { it.size.toLong() + 1 } - 1
    if (count !in 2L..1_200_000L) return this
    val coordinates = DoubleArray(2 * count.toInt())
    var offset = 0
    lines.forEachIndexed { i, line ->
        if (i > 0) { coordinates[offset++] = Double.NaN; coordinates[offset++] = Double.NaN }
        for (p in line) { coordinates[offset++] = p.lon; coordinates[offset++] = p.lat }
    }
    val points = prepare(coordinates) ?: return this
    if (points.size !in 6..1024 || points.size % 2 != 0) return this
    val boundary = List(points.size / 2) { Point(points[it * 2], points[it * 2 + 1]) }
    return copy(ring = boundary, outline = boundary)
}
