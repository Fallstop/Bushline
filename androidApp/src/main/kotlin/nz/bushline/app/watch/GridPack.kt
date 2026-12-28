package nz.bushline.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * A grid pack of map tiles on this phone (pebble/docs/formats.md, "Grid pack"), read a tile at a time. Only the
 * layers' page tables stay in memory, and the last pages used. Safe for threads; a read after [close] fails.
 */
class GridPack private constructor(val name: String, private val file: FileChannel, private val head: ByteBuffer) : Closeable {
    private class Layer(val x0: Int, val y0: Int, val cols: Int, val rows: Int, val table: Int)

    private val about: JsonObject = Json.parseToJsonElement(
        String(head.array(), JSON_AT, head.getInt(JSON_AT - 4), Charsets.UTF_8)).jsonObject
    /** What it was made for: "map", "heights" or "base". */
    val what: String? = (about["what"] as? JsonPrimitive)?.content
    private val layers = about.getValue("layers").jsonArray.associate {
        val layer = it.jsonObject
        fun int(key: String) = layer.getValue(key).jsonPrimitive.int
        layer.getValue("unit").jsonPrimitive.double to Layer(int("x0"), int("y0"), int("cols"), int("rows"), int("table"))
    }

    /** By where they are in the file, the least recently used first. */
    private val pages = object : LinkedHashMap<Long, ByteBuffer>(PAGES, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Long, ByteBuffer>) = size > PAGES
    }

    /** The tile at [x], [y] of the layer with [mpp] metres to the pixel: empty if the pack has nothing there, null if it has no such layer. */
    @Throws(IOException::class)
    fun tile(mpp: Int, x: Int, y: Int): ByteArray? {
        val layer = layers[mpp.toDouble()] ?: return null
        val column = x shr 2
        val row = y shr 2
        val at = pageAt(layer, column shr 5, row shr 5)
        if (at == 0L) return NOTHING
        val lengths = page(at)
        val slot = (row and 31) * PAGE + (column and 31)
        val length = lengths.u16(slot)
        if (length == 0) return NOTHING
        val block = at + PAGE_HEAD + lengths.sum(slot)
        val tiles = read(block, BLOCK_HEAD)
        val index = (y and 3) * 4 + (x and 3)
        val from = BLOCK_HEAD + tiles.sum(index)
        val size = tiles.u16(index)
        if (from + size > length) throw IOException("A tile of $name ends outside its block")
        return if (size == 0) NOTHING else read(block + from, size).array()
    }

    private fun pageAt(layer: Layer, x: Int, y: Int): Long {
        val column = x - layer.x0
        val row = y - layer.y0
        if (column !in 0 until layer.cols || row !in 0 until layer.rows) return 0
        return head.getInt(layer.table + 4 * (row * layer.cols + column)).toLong() and 0xffffffffL
    }

    private fun page(at: Long): ByteBuffer = synchronized(pages) { pages.getOrPut(at) { read(at, PAGE_HEAD) } }

    private fun read(at: Long, length: Int) = file.read(at, length)

    override fun close() = file.close()

    companion object {
        private const val VERSION = 1
        private const val JSON_AT = 20
        private const val PAGE = 32
        private const val PAGE_HEAD = 2 * PAGE * PAGE
        private const val BLOCK_HEAD = 2 * 4 * 4
        private const val PAGES = 32
        private val NOTHING = ByteArray(0)

        /** Opens the pack in [file], whose head is [headBytes] long. */
        @Throws(IOException::class)
        fun open(file: File, headBytes: Int): GridPack {
            val channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)
            try {
                val head = channel.read(0, headBytes)
                val magic = String(head.array(), 0, 8, Charsets.US_ASCII)
                if (magic != "BUSHGRID" || head.getInt(8) != VERSION) throw IOException("${file.name} is not a grid pack this can read")
                return GridPack(file.name, channel, head)
            } catch (e: Exception) {
                channel.close()
                throw e as? IOException ?: IOException("Cannot read ${file.name}", e)
            }
        }

        private fun FileChannel.read(at: Long, length: Int): ByteBuffer {
            val into = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
            while (into.hasRemaining()) if (read(into, at + into.position()) < 0) throw EOFException("The pack ends early")
            return into
        }

        private fun ByteBuffer.u16(index: Int) = getShort(2 * index).toInt() and 0xffff
        private fun ByteBuffer.sum(count: Int): Int { var sum = 0; for (i in 0 until count) sum += u16(i); return sum }
    }
}
