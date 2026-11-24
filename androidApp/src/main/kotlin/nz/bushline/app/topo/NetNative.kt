package nz.bushline.app.topo

/**
 * The walking network's reader and router (toporender/crates/topo-net), in the same library as the
 * Topo renderer. It does no I/O: the app hands it tile blocks and it says which it needs next.
 */
internal object NetNative {
    /** A network from the start of its file (at least the header); 0 if the bytes are not one. */
    external fun open(head: ByteArray): Long

    /** Starts a search, replacing any in progress on this handle. */
    external fun begin(handle: Long, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double)

    /** Gives the network one tile's block; false if it does not decode. */
    external fun insert(handle: Long, tile: Int, block: ByteArray): Boolean

    /** Runs the search as far as it can: the tiles it needs next, or the route. See [NetWire]. Null with no search. */
    external fun step(handle: Long): ByteArray?

    /** The nearest place on the network within [within] metres: the tiles needed first, or the answer. */
    external fun snap(handle: Long, lat: Double, lon: Double, within: Double): ByteArray?

    external fun close(handle: Long)
}
