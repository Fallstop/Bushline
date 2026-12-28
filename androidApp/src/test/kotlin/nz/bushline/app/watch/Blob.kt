package nz.bushline.app.watch

import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.watch.WatchRoute
import org.junit.Assert.assertEquals
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads a Route blob as the watch does: pebble/docs/formats.md, "Route". */
class Blob(bytes: ByteArray) {
    private val from = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private fun u8() = from.get().toInt() and 0xff
    private fun u16() = from.getShort().toInt() and 0xffff
    private fun u32() = from.getInt().toLong() and 0xffffffffL
    private fun str8() = ByteArray(u8()).also(from::get).decodeToString()
    private fun zigzag(): Int {
        var value = 0
        var shift = 0
        do { val byte = u8(); value = value or (byte and 0x7f shl shift); shift += 7 } while (byte > 127)
        return value ushr 1 xor -(value and 1)
    }

    init { assertEquals(1, u8()) }
    private val flags = u8()
    val loop = flags and 2 != 0
    val name = str8()
    val metres = u32()
    val climb = u16()
    val descent = u16()
    val minutes = u16()
    private val unit = 1 shl u8()
    private val east = from.getInt()
    private val north = from.getInt()
    val points = buildList {
        var x = 0
        var y = 0
        repeat(u16()) { x += zigzag(); y += zigzag(); add(NztmPoint(east + x.toDouble() * unit, north + y.toDouble() * unit)) }
    }
    val heights = List(u8()) { from.getShort().toInt() }
    val stops = List(u8()) { u32().let { along -> WatchRoute.Stop(along.toDouble(), u8(), u32(), str8()) } }
    val marks = List(u8()) { WatchRoute.Mark(u32().toDouble(), u32().toDouble(), u8()) }

    init { assertEquals(0, from.remaining()) }

    /** The stops in short: metres along to the nearest hundred, kind and name. */
    val passes get() = stops.map { "${Math.round(it.along / 100) * 100} ${it.kind} ${it.name}" }
}
