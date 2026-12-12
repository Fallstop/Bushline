package nz.bushline.app.topo

import nz.bushline.shared.tileapi.Point

/** The tiles of a pack touching a longitude/latitude box, as [TopoNative.tilesIn] gives them; JVM tests fake it. */
fun interface TopoIndex {
    /** Five numbers per tile (level, column, row, byte offset, byte length); null if [head] is not a pack header. */
    fun tilesIn(head: ByteArray, west: Double, south: Double, east: Double, north: Double): LongArray?

    fun tilesUnder(head: ByteArray, ring: List<Point>): LongArray? =
        tilesIn(head, ring.minOf { it.lon }, ring.minOf { it.lat }, ring.maxOf { it.lon }, ring.maxOf { it.lat })

    companion object {
        val native: TopoIndex = object : TopoIndex {
            override fun tilesIn(head: ByteArray, west: Double, south: Double, east: Double, north: Double) =
                if (TopoNative.available) TopoNative.tilesIn(head, west, south, east, north) else null

            override fun tilesUnder(head: ByteArray, ring: List<Point>): LongArray? {
                if (!TopoNative.available) return null
                if (ring.size == 4 && ring.all { p -> p.lon == ring[0].lon || p.lon == ring[2].lon } &&
                    ring.all { p -> p.lat == ring[0].lat || p.lat == ring[2].lat }) return super.tilesUnder(head, ring)
                val coordinates = DoubleArray(2 * ring.size) { i ->
                    val p = ring[i / 2]
                    if (i % 2 == 0) p.lon else p.lat
                }
                return TopoNative.tilesUnder(head, coordinates) ?: super.tilesUnder(head, ring)
            }
        }
    }
}
