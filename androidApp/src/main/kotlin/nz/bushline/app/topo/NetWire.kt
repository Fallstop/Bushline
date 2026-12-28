package nz.bushline.app.topo

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.NetworkLeg
import nz.bushline.shared.plan.NetworkPiece
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What the native network says back, as bytes (toporender/blood/net/session.blood is the other end). */
internal sealed interface NetWire {
    /** Tiles to hand over before asking again. */
    data class Need(val tiles: List<Block>) : NetWire
    data class Way(val followed: Boolean, val pieces: List<NetworkPiece>) : NetWire {
        fun leg(from: LatLon, to: LatLon): Leg = NetworkLeg.of(from, to, followed, pieces)
    }
    /** Where a point lands on the network, or null when nothing is near enough. */
    data class Place(val at: LatLon?) : NetWire

    /** A tile and the byte range of its block in the network's file. */
    data class Block(val tile: Int, val offset: Long, val length: Int)

    companion object {
        private const val MOST_POINTS = 2_000_000

        /** Null for bytes that are not an answer: the caller treats that as no network. */
        fun parse(bytes: ByteArray?): NetWire? = runCatching {
            val b = ByteBuffer.wrap(bytes ?: return null).order(ByteOrder.LITTLE_ENDIAN)
            when (b.get().toInt()) {
                0 -> Need(List(count(b, 16)) { Block(b.int, b.long, b.int) })
                1 -> {
                    val followed = b.get().toInt() != 0
                    b.double
                    Way(followed, List(count(b, 16)) {
                        val kind = b.get().toInt() and 0xff
                        val flags = b.get().toInt() and 0xff
                        val metres = b.double
                        val name = ByteArray(b.short.toInt() and 0xffff).also(b::get).decodeToString()
                        NetworkPiece(kind, flags, name.ifEmpty { null }, metres, List(count(b, 16)) { LatLon(b.double, b.double) })
                    })
                }
                2 -> (b.get().toInt() != 0).let { found -> Place(LatLon(b.double, b.double).takeIf { found }) }
                else -> null
            }
        }.getOrNull()

        /** A count whose items each take at least [each] bytes of what is left. */
        private fun count(b: ByteBuffer, each: Int): Int = b.int.also { require(it in 0..minOf(MOST_POINTS, b.remaining() / each)) }
    }
}
