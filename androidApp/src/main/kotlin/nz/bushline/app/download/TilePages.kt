package nz.bushline.app.download

import nz.bushline.shared.download.ObjectRef
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** A lease on one tile, independent of its neighbours. Compaction first
 * publishes a replacement, then moves these handles before unlinking the old file. */
class TilePart internal constructor(internal var file: File, private var offset: Int, internal val size: Int) {
    @Synchronized internal fun read(): ByteArray = RandomAccessFile(file, "r").use { source ->
        source.seek(offset.toLong())
        ByteArray(size).also(source::readFully)
    }

    @Synchronized internal fun move(target: File, start: Int) {
        file = target
        offset = start
    }

    internal fun present(length: Long) = length >= offset + size
}

/**
 * A batch shares one atomic write and one pair of syncs. Each member still
 * has the server's own SHA-256. A page's name authenticates the small table
 * of hashes and sizes, so a bad payload doesn't invalidate its siblings.
 *
 * BTP1, big endian: count, then count × (32-byte hash, 4-byte size), then
 * the original compressed bodies. Never used for externally hosted packs.
 */
internal class TilePages(private val dir: File, private val disk: DurableFiles) {
    private val tiles = mutableMapOf<String, TilePart>()
    private val pages = mutableMapOf<File, List<String>>()
    private val badHeaders = mutableSetOf<File>()

    operator fun get(hash: String) = tiles[hash]
    fun contains(ref: ObjectRef) = ref.tileLayer != null && tiles[ref.sha256]?.size?.toLong() == ref.bytes
    fun isPage(file: File) = file in pages

    fun restore() {
        val names = dir.list().orEmpty().toHashSet()
        val found = names.filter { it.startsWith(PREFIX) && it.length == PREFIX.length + 64 }
            .map { File(dir,it).let { file -> file to file.length() } }
        // If compaction was interrupted, prefer the smaller replacement
        // containing the subset still in use. GC removes duplicate rows.
        for ((file,length) in found.sortedBy { it.second }) {
            val rows = try { table(file) } catch (_: IllegalArgumentException) { null } catch (_: java.io.EOFException) { null }
            if (rows == null) continue
            pages[file] = rows.map { it.first }
            var at = headerSize(rows.size)
            for ((sha,n) in rows) {
                if (at + n <= length && sha !in tiles && sha !in names) tiles[sha] = TilePart(file,at,n)
                at += n
            }
        }
    }

    /** The in-memory offsets can still read every tile after a directory has
     * been damaged. An explicit check must catch that before a cold start. */
    fun stamp(file: File, verify: Boolean): Pair<Long,Long> {
        val length = file.length()
        if (verify) {
            val header = ByteArray(headerSize(pages.getValue(file).size))
            val valid = length >= header.size && try {
                RandomAccessFile(file,"r").use { it.readFully(header) }
                file.name == PREFIX + sha256(header)
            } catch (_: java.io.EOFException) { false }
            if (valid) badHeaders.remove(file) else badHeaders.add(file)
        }
        return (if (file in badHeaders) 0L else length) to file.lastModified()
    }

    private fun table(file: File): List<Pair<String,Int>> = RandomAccessFile(file, "r").use { input ->
        require(input.readInt() == MAGIC)
        val count = input.readInt()
        require(count in 1..MAX_ROWS)
        val header = ByteArray(headerSize(count))
        input.seek(0)
        input.readFully(header)
        require(file.name == PREFIX + sha256(header))
        val rows = ByteBuffer.wrap(header).apply { position(8) }
        var sum = 0
        List(count) {
            val digest = ByteArray(32).also(rows::get)
            val size = rows.int
            require(size in 1..MAX_BYTES - sum)
            sum += size
            hex(digest) to size
        }
    }

    fun write(refs: List<ObjectRef>, data: List<ByteArray>) {
        require(refs.size == data.size && refs.indices.all { refs[it].bytes == data[it].size.toLong() })
        store(refs.map { it.sha256 },data)
    }

    private fun store(hashes: List<String>, data: List<ByteArray>) {
        val count = hashes.size
        val length = data.sumOf { it.size }
        require(count in 1..MAX_ROWS && length in 1..MAX_BYTES)
        val head = ByteBuffer.allocate(headerSize(count))
        head.putInt(MAGIC).putInt(count)
        for (i in hashes.indices) head.put(hashes[i].hexToByteArray()).putInt(data[i].size)
        val target = File(dir,PREFIX + sha256(head.array()))
        disk.write(target,head.array(),data)
        badHeaders.remove(target)
        pages[target] = hashes
        var pos = head.capacity()
        for (i in hashes.indices) {
            val n = data[i].size
            val existing = tiles[hashes[i]]
            if (existing != null) existing.move(target,pos)
            else tiles[hashes[i]] = TilePart(target,pos,n)
            pos += n
        }
    }

    /** Ignore rejected bytes when choosing the next transfer. */
    fun reject(hash: String) { tiles.remove(hash) }

    fun collect(retained: Set<String>) {
        for ((file, hashes) in pages.toMap()) {
            val keep = hashes.filter { it in retained && tiles[it]?.file == file }
            if (keep.size == hashes.size) continue
            if (keep.isNotEmpty()) {
                // A full disk, interrupted rewrite or short file cannot
                // cost another map its last good copy. Retry at the next GC.
                try { store(keep,keep.map { tiles.getValue(it).read() }) }
                catch (_: IOException) { continue }
            }
            for (sha in hashes) if (tiles[sha]?.file == file) tiles.remove(sha)
            disk.delete(file)
            pages.remove(file)
            badHeaders.remove(file)
        }
    }

    fun bytesWhere(test: (String) -> Boolean): Long = tiles.entries.sumOf { (sha,t) ->
        if (test(sha)) t.size.toLong() else 0L
    }

    companion object {
        const val MAX_ROWS = 256
        const val MAX_BYTES = 256 * 1024
        private const val PREFIX = "tiles-"
        private const val MAGIC = 0x42545031
        private fun headerSize(rows: Int) = 8 + 36 * rows
    }
}
