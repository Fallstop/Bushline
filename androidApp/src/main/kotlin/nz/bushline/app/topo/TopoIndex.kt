package nz.bushline.app.topo

/** The tiles of a pack touching a longitude/latitude box, as [TopoNative.tilesIn] gives them; JVM tests fake it. */
fun interface TopoIndex {
    /** Five numbers per tile (level, column, row, byte offset, byte length); null if [head] is not a pack header. */
    fun tilesIn(head: ByteArray, west: Double, south: Double, east: Double, north: Double): LongArray?

    companion object {
        val native = TopoIndex { head, w, s, e, n -> if (TopoNative.available) TopoNative.tilesIn(head, w, s, e, n) else null }
    }
}
