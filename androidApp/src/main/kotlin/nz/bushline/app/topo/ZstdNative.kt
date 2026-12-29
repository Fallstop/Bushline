package nz.bushline.app.topo

/** Unpacks zstd, which Android has no code for. JVM tests pretend one. */
interface Zstd {
    /** False when this build cannot: then the same data has to be had packed otherwise. Loads the library. */
    val available: Boolean

    /** Fills [out] from [frame]. False, with [out] perhaps filled in part, unless the frame holds exactly as many bytes. */
    fun unpack(frame: ByteArray, out: ByteArray): Boolean
}

/** The real one, in the same library as the Topo renderer (toporender/blood/app). */
internal object ZstdNative : Zstd {
    override val available get() = TopoNative.available
    external override fun unpack(frame: ByteArray, out: ByteArray): Boolean
}
