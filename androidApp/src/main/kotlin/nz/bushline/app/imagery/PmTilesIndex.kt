package nz.bushline.app.imagery

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/** Read-only PMTiles v3 reader. Leaf directories are loaded only when their tiles are requested. */
class PmTilesIndex private constructor(private val file: File, val header: Header, private val entries: List<Entry>) {
    data class Header(
        val rootOffset: Long, val rootLength: Long, val leafOffset: Long, val tileDataOffset: Long,
        val internalCompression: Int, val tileCompression: Int, val tileType: Int, val minZoom: Int, val maxZoom: Int,
        val leafLength: Long = 0,
    )

    data class Entry(val tileId: Long, val offset: Long, val length: Int, val runLength: Long)
    private val leaves = LinkedHashMap<Pair<Long, Int>, List<Entry>>(16, 0.75f, true)
    private var cachedEntries = 0

    val tileCount: Long get() = allEntries(entries, 0).sumOf { it.runLength }

    fun tile(z: Int, x: Long, y: Long): ByteArray? {
        val id = tileId(z, x, y)
        var directory = entries
        repeat(4) {
            var lo = 0
            var hi = directory.lastIndex
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (directory[mid].tileId <= id) lo = mid + 1 else hi = mid - 1
            }
            val entry = directory.getOrNull(hi) ?: return null
            if (entry.runLength > 0) return if (id - entry.tileId < entry.runLength)
                read(header.tileDataOffset + entry.offset, entry.length) else null
            directory = leaf(entry)
        }
        error("malformed PMTiles directory depth")
    }

    /** Every directory entry that points at tile data, leaf directories read as needed. */
    fun ranges(): Sequence<Entry> = allEntries(entries, 0)

    fun forEachBody(block: (ByteArray) -> Unit) {
        val seen = HashSet<Long>()
        allEntries(entries, 0).forEach { if (seen.add(it.offset)) block(read(header.tileDataOffset + it.offset, it.length)) }
    }

    private fun allEntries(directory: List<Entry>, depth: Int): Sequence<Entry> = sequence {
        require(depth < 4) { "malformed PMTiles directory depth" }
        for (entry in directory) {
            if (entry.runLength > 0) yield(entry) else yieldAll(allEntries(leaf(entry), depth + 1))
        }
    }

    @Synchronized private fun leaf(entry: Entry): List<Entry> {
        val key = entry.offset to entry.length
        return leaves[key] ?: readDirectory(read(header.leafOffset + entry.offset, checkedLength(entry.length.toLong())), header).also { decoded ->
            // Bound retained entries, not just directory count: leaf sizes vary by archive.
            if (decoded.size <= 8192) {
                while (leaves.isNotEmpty() && (cachedEntries + decoded.size > 8192 || leaves.size >= 16)) {
                    val oldest = leaves.entries.iterator()
                    cachedEntries -= oldest.next().value.size
                    oldest.remove()
                }
                leaves[key] = decoded
                cachedEntries += decoded.size
            }
        }
    }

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
                minZoom = raw[100].toInt() and 0xff, maxZoom = raw[101].toInt() and 0xff, leafLength = b.getLong(48),
            )
            require(h.internalCompression in setOf(COMPRESSION_NONE, COMPRESSION_GZIP)) { "unsupported directory compression" }
            val root = ByteArray(checkedLength(h.rootLength)).also { f.seek(h.rootOffset); f.readFully(it) }
            PmTilesIndex(file, h, readDirectory(root, h))
        }

        private fun checkedLength(length: Long): Int {
            require(length in 1..(32L shl 20)) { "malformed PMTiles directory" }
            return length.toInt()
        }

        private fun readDirectory(bytes: ByteArray, header: Header): List<Entry> =
            directory(if (header.internalCompression == COMPRESSION_GZIP) gunzip(bytes) else bytes)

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

        /** The tile with Hilbert id [id]: the inverse of [tileId]. */
        fun tileOf(id: Long): Triple<Int, Long, Long> {
            var acc = 0L
            for (z in 0..26) {
                val count = 1L shl (2 * z)
                if (id < acc + count) {
                    var t = id - acc; var x = 0L; var y = 0L; var s = 1L
                    while (s < (1L shl z)) {
                        val rx = 1L and (t / 2); val ry = 1L and (t xor rx)
                        if (ry == 0L) {
                            if (rx == 1L) { x = s - 1 - x; y = s - 1 - y }
                            val tmp = x; x = y; y = tmp
                        }
                        x += s * rx; y += s * ry; t /= 4; s *= 2
                    }
                    return Triple(z, x, y)
                }
                acc += count
            }
            error("tile id out of range")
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
