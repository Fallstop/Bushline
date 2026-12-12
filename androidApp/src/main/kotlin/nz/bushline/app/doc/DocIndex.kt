package nz.bushline.app.doc

import nz.bushline.app.storage.VertexBlock
import nz.bushline.app.tileapi.DatasetStore
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Rebuildable launch indexes. Only use after DatasetStore has verified the actual files.
 * Bind each to the descriptor, including the byte ranges used for a guide. The gzip trailer
 * must validate before publishing. A stale or damaged index, or no room, costs a parse.
 */
internal object DocIndex {
    private const val BUFFER = 64 * 1024
    private const val VERSION = 1
    private const val LIMIT = 64 * 1024 * 1024

    data class Features(val tracks: List<DocTrack>, val huts: List<DocHut>, val campsites: List<DocHut>)

    fun features(cache: DatasetStore.Index?, revision: String, parse: () -> Features): Features =
        get(cache, "doc-$VERSION-$revision", parse, {
            Features(list { track() }, list { hut() }, list { hut() })
        }) { data ->
            list(data.tracks) { track(it) }
            list(data.huts) { hut(it) }
            list(data.campsites) { hut(it) }
        }

    fun guide(cache: DatasetStore.Index?, revision: String, parse: () -> Map<String, List<GuideRef>>): Map<String, List<GuideRef>> =
        get(cache, "guide-$VERSION-$revision", parse, {
            buildMap {
                for (key in DocGuide.POINT_FILES) if (input.readBoolean()) put(key, list { ref() })
            }
        }) { index ->
            for (key in DocGuide.POINT_FILES) {
                val group = index[key]
                out.writeBoolean(group != null)
                if (group != null) list(group) { ref(it) }
            }
        }

    private fun <T> get(cache: DatasetStore.Index?, key: String, parse: () -> T, read: Reader.() -> T, write: Writer.(T) -> Unit): T {
        val file = cache?.file ?: return parse()
        if (file.isFile && file.length() in 1..LIMIT.toLong()) {
            try {
                file.inputStream().use { raw ->
                    GZIPInputStream(raw, BUFFER).source().buffer().use { input ->
                        if (input.readUtf8(input.readShort().toLong() and 65535) == key) {
                            val value = Reader(input).read()
                            require(input.exhausted())
                            return value
                        }
                    }
                }
            } catch (_: Exception) {
                // Interrupted write, damaged bytes or stale format. The verified dataset is authoritative.
            }
        }
        val value = parse()
        cache.writes.execute { save(file, key) { write(value) } }
        return value
    }

    /** The fixed temporary name also bounds leftover space after a process death. */
    @Synchronized private fun save(file: File, key: String, write: Writer.() -> Unit) {
        try {
            val temp = File(file.parentFile, file.name + "~tmp")
            try {
                temp.outputStream().use { raw ->
                    DataOutputStream(GZIPOutputStream(raw, BUFFER).buffered(BUFFER)).use { out ->
                        out.writeShort(key.length)
                        out.writeBytes(key)
                        Writer(out).write()
                    }
                }
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
        } catch (_: Exception) {
            // No space for an optional index. A successful parse is still usable.
        }
    }

    /** Strings such as DOC field names, track classes and status recur across thousands of features. */
    private class Writer(val out: DataOutputStream) {
        private val strings = HashMap<String, Int>()
        private val block = VertexBlock()

        private fun text(s: String?) {
            if (s == null) return out.writeInt(0)
            val ref = strings[s]
            if (ref != null) return out.writeInt(ref)
            strings[s] = strings.size + 1
            val bytes = s.encodeToByteArray()
            out.writeInt(-1 - bytes.size)
            out.write(bytes)
        }

        inline fun <T> list(items: List<T>, item: (T) -> Unit) {
            out.writeInt(items.size)
            for (value in items) item(value)
        }

        private fun fields(values: Map<String, List<String?>>) {
            out.writeInt(values.size)
            for ((key, group) in values) {
                text(key)
                list(group) { text(it) }
            }
        }

        fun track(t: DocTrack) {
            text(t.id); text(t.assetId); text(t.name)
            list(t.parts) { part ->
                out.writeInt(part.size)
                for (start in part.indices step VertexBlock.BLOCK) {
                    val length = block.packDoc(part, start, minOf(VertexBlock.BLOCK, part.size - start))
                    out.writeInt(length)
                    out.write(block.bytes, 0, length)
                }
            }
            fields(t.characteristics); text(t.qualityNote); out.writeBoolean(t.clipped)
        }

        private fun point(p: LatLon) {
            out.writeDouble(p.lat); out.writeDouble(p.lon)
            out.writeBoolean(p.ele != null)
            p.ele?.let(out::writeDouble)
        }

        fun hut(h: DocHut) {
            text(h.id); text(h.assetId); text(h.name); point(h.position); text(h.kind); fields(h.characteristics)
        }

        fun ref(r: GuideRef) {
            text(r.id); text(r.kind); text(r.name)
            out.writeBoolean(r.at != null)
            r.at?.let(::point)
            text(r.difficulty); text(r.time)
            out.writeInt(r.start); out.writeInt(r.end); out.writeInt(r.bunks ?: 0)
            out.writeBoolean(r.bounds != null)
            r.bounds?.let {
                out.writeDouble(it.west); out.writeDouble(it.south); out.writeDouble(it.east); out.writeDouble(it.north)
            }
        }
    }

    private fun BufferedSource.readBoolean() = readByte().toInt() != 0
    private fun BufferedSource.readDouble() = Double.fromBits(readLong())

    private class Reader(val input: BufferedSource) {
        private val strings = ArrayList<String>()
        private val block = VertexBlock()
        private var budget = LIMIT

        /** Bound allocations from corrupt length fields even before reaching the CRC. */
        private fun count(n: Int = input.readInt(), cost: Int = 32): Int {
            require(n in 0..(budget / cost))
            budget -= n * cost
            return n
        }

        private fun text(): String? {
            val ref = input.readInt()
            if (ref >= 0) return if (ref == 0) null else strings[ref - 1]
            val s = input.readUtf8(count(-1 - ref, 1).toLong())
            strings.add(s)
            return s
        }

        inline fun <T> list(item: () -> T) = List(count()) { item() }

        private fun fields(): Map<String, List<String?>> {
            val size = count()
            if (size == 0) return emptyMap()
            val result = LinkedHashMap<String, List<String?>>(size)
            repeat(size) { result[text()!!] = list { text() } }
            return result
        }

        private fun part(): List<LatLon> {
            val n = count()
            val points = ArrayList<LatLon>(n)
            for (start in 0 until n step VertexBlock.BLOCK) {
                val length = input.readInt()
                require(length in 1..block.bytes.size)
                var at = 0
                while (at < length) {
                    val n = input.read(block.bytes, at, length - at)
                    require(n > 0)
                    at += n
                }
                block.unpackDoc(length, minOf(VertexBlock.BLOCK, n - start), points)
            }
            return points
        }

        fun track() = DocTrack(text()!!, text()!!, text()!!, list { part() }, fields(), text(), input.readBoolean())

        private fun point() = LatLon(input.readDouble(), input.readDouble(), if (input.readBoolean()) input.readDouble() else null)

        fun hut() = DocHut(text()!!, text()!!, text()!!, point(), text(), fields())

        fun ref() = GuideRef(
            text()!!, text(), text()!!, if (input.readBoolean()) point() else null,
            text(), text(), input.readInt(), input.readInt(), input.readInt().takeIf { it > 0 },
            if (input.readBoolean()) BoundingBox(input.readDouble(), input.readDouble(), input.readDouble(), input.readDouble()) else null,
        )
    }
}
