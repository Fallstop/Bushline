package nz.bushline.app.library

import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.RecordingIndex
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.app.tracking.JournalFrames
import nz.bushline.shared.tracking.WalkTrail
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32

/**
 * A recording has one source of truth, the append-only journal. Keep just enough beside
 * large finished walks for the Library and search. A damaged or stale index is a cache miss.
 * No operation here ever opens a journal for writing, including when its tail is incomplete.
 */
internal class RecordingFiles(private val dir: File, private val durable: DurableFiles = DurableFiles()) {
    private val cache = File(dir, "index")
    private fun journal(id: String) = File(dir, "$id.btrack")
    private fun receipt(id: String) = File(cache, "$id.bwi")

    fun summary(file: File): RecordingSummary? {
        val id = file.nameWithoutExtension
        val title = File(dir, "$id.title").takeIf { it.isFile }?.readText()?.ifBlank { null } ?: "Walk"
        val saved = receipt(id)
        if (saved.isFile) {
            val cached = runCatching { readIndex(saved, file, title) }.getOrNull()
            if (cached != null) return cached
        }
        val size = file.length()
        val stamp = file.lastModified()
        val full = readJournal(file, title) {} ?: return null
        // Compute these on the Library worker, even for a short recording.
        val box = full.bounds ?: return full
        val distance = full.distance
        val fixes = full.fixCount
        if (fixes <= INLINE || size != file.length() || stamp != file.lastModified()) return full
        val index = RecordingIndex(size, stamp, distance, box, fixes, full.runs.size, outline(full))
        val compact = full.copy(runs = emptyList(), index = index)
        runCatching {
            cache.mkdirs()
            durable.write(saved, encode(compact, index))
        }
        return compact
    }

    fun open(entry: RecordingSummary, checkActive: () -> Unit = {}): RecordingSummary {
        val index = entry.index ?: return entry
        require(validId(entry.id))
        val file = journal(entry.id)
        check(matches(file, index)) { "The walk changed on disk" }
        val full = checkNotNull(readJournal(file, entry.title, checkActive))
        check(matches(file, index) && full.fixCount == index.fixCount && full.runCount == index.runCount)
        return full
    }

    fun forget(id: String) {
        if (validId(id)) receipt(id).delete()
    }

    private fun matches(file: File, i: RecordingIndex) =
        file.isFile && file.length() == i.bytes && file.lastModified() == i.modified

    /** Consume one verified frame at a time. In particular, do not keep position fixes,
     * progress candidates and section definitions in memory alongside a second copy of the trail. */
    private fun readJournal(file: File, title: String, checkActive: () -> Unit): RecordingSummary? {
        val trail = WalkTrail()
        var start: ClockReading? = null
        var last: ClockReading? = null
        var nanos = 0L
        var lastPosition = 0L
        var cutShort = false
        var finished = false
        file.inputStream().use { input ->
            var session: String? = null
            JournalFrames().read(input, input.channel.size(), checkActive, includeSection = false) { record ->
                check(!finished)
                if (start == null) {
                    check(record.kind == RecordKind.START)
                    session = record.sessionId
                    start = record.time
                } else check(record.kind != RecordKind.START && session == record.sessionId)
                nanos += last?.until(record.time) ?: 0
                last = record.time
                when {
                    record.kind == RecordKind.FIX -> { lastPosition = nanos; cutShort = false }
                    record.kind == RecordKind.RESUME -> cutShort = false
                    record.gap == GapReason.PROCESS_RESTART || record.gap == GapReason.REBOOT -> cutShort = true
                }
                if (record.kind == RecordKind.STOP) finished = true
                trail.take(record)
            }
        }
        // The app was closed in the middle of the walk and nobody carried it on. When it was ended says nothing of the walk.
        if (cutShort) nanos = lastPosition
        val began = (start ?: return null).wallTimeMillis
        return RecordingSummary(file.nameWithoutExtension, title, began, began + nanos / 1_000_000, trail.runs(), finished)
    }

    /** Even a walk with many GPS gaps has a small index. Never join distant runs in a sketch. */
    private fun outline(walk: RecordingSummary): List<List<LatLon>> {
        val stride = (walk.fixCount + OUTLINE - 1) / OUTLINE
        val lines = mutableListOf<List<LatLon>>()
        var next = 0
        for (run in walk.runs) {
            if (next < run.size) {
                val line = mutableListOf<LatLon>()
                if (next != 0) line += run.first().at
                while (next < run.size) {
                    line += run[next].at
                    next += stride
                }
                if (line.last() != run.last().at) line += run.last().at
                lines += line
            }
            next -= run.size
        }
        return lines
    }

    private fun encode(walk: RecordingSummary, i: RecordingIndex): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeLong(i.bytes)
            out.writeLong(i.modified)
            out.writeLong(walk.startedMillis)
            out.writeLong(walk.endedMillis)
            out.writeBoolean(walk.finished)
            out.writeDouble(i.distance)
            out.writeInt(i.fixCount)
            out.writeInt(i.runCount)
            out.writeDouble(i.bounds.west)
            out.writeDouble(i.bounds.south)
            out.writeDouble(i.bounds.east)
            out.writeDouble(i.bounds.north)
            out.writeInt(i.outline.size)
            for (line in i.outline) {
                out.writeInt(line.size)
                for (p in line) { out.writeDouble(p.lat); out.writeDouble(p.lon) }
            }
            out.writeInt(SessionJournal.crc(bytes.toByteArray()))
        }
        return bytes.toByteArray()
    }

    private fun readIndex(saved: File, file: File, title: String): RecordingSummary {
        val bytes = saved.boundedBytes(8192)
        val crc = CRC32().apply { update(bytes, 0, bytes.size - 4) }.value.toInt()
        return DataInputStream(bytes.inputStream()).use { input ->
            check(input.readInt() == MAGIC)
            val length = input.readLong()
            val stamp = input.readLong()
            check(length == file.length() && stamp == file.lastModified())
            val start = input.readLong()
            val end = input.readLong()
            val finished = input.readBoolean()
            val distance = input.readDouble()
            val count = input.readInt()
            val runs = input.readInt()
            check(distance.isFinite() && distance >= 0 && count > INLINE && runs in 1..count)
            val box = BoundingBox(input.readDouble(), input.readDouble(), input.readDouble(), input.readDouble())
            val lines = List(input.readInt().also { require(it in 1..OUTLINE) }) {
                List(input.readInt().also { require(it in 1..OUTLINE + 2) }) {
                    LatLon(input.readDouble(), input.readDouble()).also { check(it in box) }
                }
            }
            check(input.readInt() == crc && input.read() == -1)
            val index = RecordingIndex(length, stamp, distance, box, count, runs, lines)
            RecordingSummary(file.nameWithoutExtension, title, start, end, emptyList(), finished, index)
        }
    }

    companion object {
        private const val MAGIC = 0x42574933 // BWI3
        private const val INLINE = 128
        private const val OUTLINE = 96

        /** Nanoseconds by the clock that nobody can set, or over a restart of the phone by the one on the wall. */
        private fun ClockReading.until(next: ClockReading) =
            if (next.bootId == bootId) next.elapsedNanos - elapsedNanos else maxOf(0, next.wallTimeMillis - wallTimeMillis) * 1_000_000

        fun validId(id: String) = id.isNotBlank() && '/' !in id && ".." !in id && '\u0000' !in id
    }
}
