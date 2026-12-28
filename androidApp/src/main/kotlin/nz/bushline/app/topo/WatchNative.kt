package nz.bushline.app.topo

/**
 * Draws tiles for the Pebble watch from level 0 blocks of a Topo50 pack, without a GPU (toporender/blood/watch). It does
 * no I/O: a kit says which blocks it needs next. A kit is for one thread at a time. JVM tests pretend one.
 */
interface WatchDrawing {
    /**
     * A kit for the pack whose file starts with [head], or 0 if it cannot draw the watch's map: the pack does not say what
     * print hides (toporender/style/README.md), or this build has no renderer for the watch, as on emulators.
     */
    fun open(head: ByteArray): Long

    /** Goes on at [level] 0, 1 or 2: 4, 8 or 16 m to the pixel. */
    fun begin(kit: Long, level: Int): Boolean

    /** Column and row of each tile of the pack whose block the watch's tile still lacks. With those, it may need more. */
    fun needs(kit: Long, x: Int, y: Int): IntArray?

    /** [ADDED], [DAMAGED] if [block] does not decode, or anything else if the kit has failed. */
    fun add(kit: Long, tx: Int, ty: Int, block: ByteArray): Int

    /** The tile's pixels as the watch reads them: empty for plain paper, and null if the kit has failed. */
    fun tile(kit: Long, x: Int, y: Int): ByteArray?

    /** Also for one that has failed, which can do nothing more. */
    fun close(kit: Long)

    companion object {
        /** As in toporender/blood/app/wire.blood. */
        const val ADDED = 1
        const val DAMAGED = 6
    }
}

/** The real one, in the same library as the Topo renderer (toporender/crates/topo-android). */
internal object WatchNative : WatchDrawing {
    override fun open(head: ByteArray): Long =
        // A build whose library predates this has no such function.
        if (!TopoNative.available) 0 else try { openKit(head) } catch (_: UnsatisfiedLinkError) { 0 }

    private external fun openKit(head: ByteArray): Long
    external override fun begin(kit: Long, level: Int): Boolean
    external override fun needs(kit: Long, x: Int, y: Int): IntArray?
    external override fun add(kit: Long, tx: Int, ty: Int, block: ByteArray): Int
    external override fun tile(kit: Long, x: Int, y: Int): ByteArray?
    external override fun close(kit: Long)
}
