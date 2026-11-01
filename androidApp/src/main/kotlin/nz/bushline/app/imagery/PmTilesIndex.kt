package nz.bushline.app.imagery

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/**
 * Read-only PMTiles v3 index, enough to fetch named tiles for decode checks. MapLibre reads the
 * archive itself; this exists so the app can probe exactly the bytes the renderer will be given.
 */
class PmTilesIndex private constructor(private val file: File, val header: Header, private val entries: List<Entry>) {
    data class Header(
        val rootOffset: Long, val rootLength: Long, val leafOffset: Long, val tileDataOffset: Long,
        val internalCompression: Int, val tileCompression: Int, val tileType: Int, val minZoom: Int, val maxZoom: Int,
    )

    /** A tile run: ids [tileId, tileId + runLength) share bytes at [offset], relative to the tile data section. */
    data class Entry(val tileId: Long, val offset: Long, val length: Int, val runLength: Long)

    val tileCount: Long get() = entries.sumOf { it.runLength }

    fun tile(z: Int, x: Long, y: Long): ByteArray? {
        val id = tileId(z, x, y)
        var lo = 0
        var hi = entries.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val e = entries[mid]
            when {
                id < e.tileId -> hi = mid - 1
                id >= e.tileId + e.runLength -> lo = mid + 1
                else -> return read(header.tileDataOffset + e.offset, e.length)
            }
        }
        return null
    }

    /** Every distinct stored tile body, in archive order. */
    fun forEachBody(block: (ByteArray) -> Unit) = entries.distinctBy { it.offset }.forEach { block(read(header.tileDataOffset + it.offset, it.length)) }

    private fun read(offset: Long, length: Int): ByteArray = RandomAccessFile(file, "r").use { f ->
        ByteArray(length).also { f.seek(offset); f.readFully(it) }
    }

    companion object {
        const val TILE_TYPE_AVIF = 5
        private const val COMPRESSION_NONE = 1
        private const val COMPRESSION_GZIP = 2

        fun open(file: File): PmTilesIndex = RandomAccessFile(file, "r").use { f ->
            val raw = ByteArray(127).also { f.readFully(it) }
            require(String(raw, 0, 7, Charsets.US_ASCII) == "PMTiles" && raw[7].toInt() == 3) { "not a PMTiles v3 archive" }
            val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val h = Header(
                rootOffset = b.getLong(8), rootLength = b.getLong(16), leafOffset = b.getLong(40), tileDataOffset = b.getLong(56),
                internalCompression = raw[97].toInt(), tileCompression = raw[98].toInt(), tileType = raw[99].toInt(),
                minZoom = raw[100].toInt() and 0xff, maxZoom = raw[101].toInt() and 0xff,
            )
            require(h.internalCompression in setOf(COMPRESSION_NONE, COMPRESSION_GZIP)) { "unsupported directory compression" }
            val out = mutableListOf<Entry>()
            fun walk(offset: Long, length: Long, depth: Int) {
                require(depth < 4 && length in 1..(32L shl 20)) { "malformed PMTiles directory" }
                val bytes = ByteArray(length.toInt()).also { f.seek(offset); f.readFully(it) }
                for (e in directory(if (h.internalCompression == COMPRESSION_GZIP) gunzip(bytes) else bytes)) {
                    if (e.runLength == 0L) walk(h.leafOffset + e.offset, e.length.toLong(), depth + 1) else out += e
                }
            }
            walk(h.rootOffset, h.rootLength, 0)
            PmTilesIndex(file, h, out.sortedBy { it.tileId })
        }

        /** Hilbert tile id, as in the PMTiles v3 specification and reference implementation. */
        fun tileId(z: Int, x: Long, y: Long): Long {
            require(z in 0..26 && x in 0 until (1L shl z) && y in 0 until (1L shl z)) { "tile out of range" }
            var acc = ((1L shl (z * 2)) - 1) / 3
            var tx = x
            var ty = y
            for (a in z - 1 downTo 0) {
                val s = 1L shl a
                val rx = s and tx
                val ry = s and ty
                acc += ((3 * rx) xor ry) * s
                if (ry == 0L) {
                    if (rx != 0L) { tx = s - 1 - tx; ty = s - 1 - ty }
                    val t = tx; tx = ty; ty = t
                }
            }
            return acc
        }

        private fun gunzip(b: ByteArray) = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

        private fun directory(b: ByteArray): List<Entry> {
            var pos = 0
            fun varint(): Long {
                var shift = 0
                var v = 0L
                while (true) {
                    val byte = b[pos++].toLong() and 0xff
                    v = v or ((byte and 0x7f) shl shift)
                    if (byte < 0x80) return v
                    shift += 7
                    require(shift < 64) { "bad varint" }
                }
            }
            val n = varint().toInt().also { require(it in 0..10_000_000) }
            val ids = LongArray(n)
            var last = 0L
            for (i in 0 until n) { last += varint(); ids[i] = last }
            val runs = LongArray(n) { varint() }
            val lengths = IntArray(n) { varint().toInt() }
            val offsets = LongArray(n)
            for (i in 0 until n) {
                val v = varint()
                offsets[i] = if (v == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else v - 1
            }
            return List(n) { Entry(ids[it], offsets[it], lengths[it], runs[it]) }
        }
    }
}
