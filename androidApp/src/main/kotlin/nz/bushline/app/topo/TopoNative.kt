package nz.bushline.app.topo

/** The numbers are those of toporender/blood/app/app.blood. An absent tile outside a sheet is not a failed download. */
enum class TopoDetail { Normal, Partial, Missing, Reduced }

/** What the native layer asks of the app; called on its own threads. */
interface TopoSink {
    /** One tile's compressed block of pack [source] ([length] bytes at [offset]), or null when it cannot be had now. May block. */
    fun block(source: Int, level: Int, tx: Int, ty: Int, offset: Long, length: Int): ByteArray?

    /** The renderer could not decode [bytes]. A later request can repair the local copy. */
    fun reject(source: Int, level: Int, tx: Int, ty: Int, bytes: ByteArray)

    /** The layer has something new to draw. */
    fun repaint()

    /** Only called when the settled screen's coverage changes. */
    fun detail(value: Int)
}

/** The vector Topo renderer (toporender/blood/app), which draws inside MapLibre's own frame. */
internal object TopoNative {
    const val MAIN = 0
    const val OVERVIEW = 1

    /** False when the library is missing from this build; the map then has no Topo layer. */
    val available: Boolean = runCatching { System.loadLibrary("bushline_topo") }
        .onFailure { android.util.Log.e("Topo", "Vector Topo renderer not loaded", it) }.isSuccess

    /**
     * A layer drawing through [sink]; the budgets are GPU bytes for each pack's tiles and for drawn cells, and
     * [cacheDir] is where the GPU driver's compiled pipelines are kept between launches. 0 on failure.
     */
    external fun create(sink: TopoSink, tileBytes: Long, cellBytes: Long, density: Float, sdk: Int, cacheDir: String?): Long

    /** A host for one MapLibre CustomLayer, which then owns it; 0 if this MapLibre build cannot take one. */
    external fun newHost(handle: Long): Long

    /** Bits for blocks that do not decode. A negative value means the batch could not be checked. */
    external fun checkBlocks(head: ByteArray, blocks: Array<ByteArray>): Long

    external fun setOffline(handle: Long, offline: Boolean)

    /** Sets pack [slot] from the start of its file (at least the header), or clears it with null. [maxUpp] 0 means no limit. */
    external fun setPack(handle: Long, slot: Int, source: Int, head: ByteArray?, maxUpp: Double): Boolean

    external fun setMoving(handle: Long, moving: Boolean)

    /** Asks again for tiles that could not be read. */
    external fun retry(handle: Long)

    /** See [TopoStats]. */
    external fun stats(handle: Long): DoubleArray?

    external fun destroy(handle: Long)

    /**
     * The tiles of the pack whose file starts with [head] that touch a longitude/latitude box, on every level:
     * five numbers each (level, column, row, byte offset, byte length). Null if [head] is not a pack header.
     */
    external fun tilesIn(head: ByteArray, west: Double, south: Double, east: Double, north: Double): LongArray?

    /** A simple geographic boundary and the intersecting pack tiles, in the same format as tilesIn. */
    external fun tilesUnder(head: ByteArray, coordinates: DoubleArray): LongArray?

    /** Interleaved longitude, latitude. NaN pairs separate disjoint runs. Null keeps the rectangle. */
    external fun tripOutline(coordinates: DoubleArray): DoubleArray?

    /** Whether the system property debug.bushline.topo.log asks for timings in logcat. */
    external fun logging(): Boolean
}

/** A reading of the layer's counters. */
data class TopoStats(
    val frames: Long, val cells: Long, val prepareMs: Double, val worstPrepareMs: Double, val quads: Int, val missing: Int,
    val tileBytes: Long, val cellBytes: Long, val overview: Boolean, val tooWide: Boolean, val failed: Boolean,
) {
    companion object {
        fun of(v: DoubleArray?): TopoStats? = v?.takeIf { it.size >= 11 }?.let {
            TopoStats(it[0].toLong(), it[1].toLong(), it[2], it[3], it[4].toInt(), it[5].toInt(), it[6].toLong(), it[7].toLong(), it[8] != 0.0, it[9] != 0.0, it[10] != 0.0)
        }
    }
}
