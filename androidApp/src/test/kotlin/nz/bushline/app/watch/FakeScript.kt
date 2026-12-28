package nz.bushline.app.watch

import nz.bushline.shared.watch.WatchLine
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WatchTold
import nz.bushline.shared.watch.WatchWriter
import nz.bushline.shared.watch.WristWalk
import nz.bushline.shared.geo.NztmPoint
import java.util.zip.CRC32

/** The phone script's side of LINE, written from pebble/docs/formats.md. It has over what no Library has said it has. */
class FakeScript(vararg things: Thing) {
    class Thing(val id: Int, val kind: Int, val bytes: ByteArray)

    val things = things.toMutableList()
    private val told = HashMap<Int, MutableSet<Int>>()
    private var library = 0
    /** It is of a version that knows nothing of all this. */
    var deaf = false
    /** Changes a piece on its way. */
    var garble: (ByteArray) -> ByteArray = { it }

    fun has(library: Int) = told[library].orEmpty()
    fun offers() = listOf(list())

    /** [body] is what Bushline says, without its type. */
    fun answer(body: ByteArray): List<ByteArray> = if (deaf) emptyList() else when (body[0].toInt()) {
        0 -> { library = WatchLink.int(body, 1); offers() }
        1 -> {
            val thing = things.firstOrNull { it.id == WatchLink.int(body, 1) }
            val from = WatchLink.int(body, 5)
            check(body[9] in 1..4 && body.size == 10)
            if (thing == null) emptyList() else (0 until body[9]).map { from + it * 200 }.filter { it < thing.bytes.size }.map { at ->
                WatchWriter().u8(1).i32(thing.id).i32(at).done() + garble(thing.bytes.copyOfRange(at, minOf(at + 200, thing.bytes.size)))
            }
        }
        2 -> { told.getOrPut(library, ::HashSet) += WatchLink.int(body, 1); emptyList() }
        else -> error("Not one of LINE's")
    }

    private fun list() = things.filter { it.id !in has(library) }.take(15).fold(WatchWriter().u8(0)) { to, it ->
        to.i32(it.id).u8(it.kind).i32(it.bytes.size).i32(CRC32().apply { update(it.bytes) }.value.toInt())
    }.done()

    companion object {
        /** As fixes.ts writes it, with 5 m to the east every second. */
        fun walk(started: Int, name: String = "Loop", count: Int = 60, east: Int = 1_600_000, north: Int = 5_400_000) = Thing(started, Gift.WALK, WatchWriter().run {
            u8(WristWalk.VERSION).str8(name).i32(5 * count).i32(count).u16(0).u16(0)
            varint((started + 1L) * 2 + 1).zigzag(east).zigzag(north).varint(201)
            repeat(count - 1) { varint(2).zigzag(5).zigzag(it % 3 - 1).varint(1L + it % 2) }
            done()
        })

        fun route(id: Int, name: String = "Ridge", east: Int = 1_600_000) = Thing(id, Gift.ROUTE,
            WatchLine(List(300) { NztmPoint(east + it * 20.0, 5_400_000.0 + it * it % 97) }).route(WatchTold(name)).encodeSimplified()!!)

        fun WatchWriter.varint(value: Long) = apply {
            var left = value
            while (left > 127) { u8((left and 127 or 128).toInt()); left = left shr 7 }
            u8(left.toInt())
        }
    }
}
