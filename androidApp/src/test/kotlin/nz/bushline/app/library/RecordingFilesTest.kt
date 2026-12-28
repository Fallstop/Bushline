package nz.bushline.app.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.gpx.GpxReader
import nz.bushline.shared.gpx.GpxResult
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class RecordingFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "w.btrack")
    private val index get() = File(temp.root, "index/w.bwi")
    private val files get() = RecordingFiles(temp.root)
    private fun time(i: Int) = ClockReading("boot", i * 1_000_000_000L, 1_790_000_000_000L + i * 1000)

    private fun record(count: Int = 450, run: Int = 150, finish: Boolean = true) {
        SessionJournal(file, JournalBatch(10_000, 1024 * 1024)).use { journal ->
            fun add(kind: RecordKind, i: Int, fix: PositionFix? = null) {
                journal.append(SessionRecord(journal.nextSequence, kind, time(i), "w", fix = fix), durable = false)
            }
            add(RecordKind.START, 0)
            repeat(count) { i ->
                if (i != 0 && i % run == 0) {
                    if (i == run) add(RecordKind.GAP, i) else {
                        add(RecordKind.PAUSE, i)
                        add(RecordKind.RESUME, i)
                    }
                }
                val lon = 173.0 + (i / run) * 0.01 + (i % run) / 100_000.0
                add(RecordKind.FIX, i + 1, PositionFix(-41.0, lon, time(i + 1), "gps", false, 3.25))
            }
            if (finish) add(RecordKind.STOP, count + 1)
        }
    }

    @Test fun cacheAndFullOpenAgreeOnGapsDistanceBoundsDatesAndGpx() {
        record()
        val bytes = file.readBytes()
        val item = files.summary(file)!!
        assertNotNull(item.index)
        assertTrue(item.runs.isEmpty())
        assertTrue(index.length() in 100..2048)
        assertEquals(item, files.summary(file))
        assertTrue(item.finished)
        assertEquals(3, item.runCount)
        assertEquals(450, item.fixCount)
        assertEquals(time(0).wallTimeMillis, item.startedMillis)
        assertEquals(time(451).wallTimeMillis, item.endedMillis)
        assertEquals(3, item.index!!.outline.size)
        assertTrue(item.distance in 373.0..379.0)
        assertThrows(IllegalStateException::class.java) { item.lines }
        assertThrows(IllegalStateException::class.java) { Exchange.recordingGpx(item) }

        val full = files.open(item)
        assertEquals(full.bounds, item.bounds)
        assertEquals(full.distance, item.distance, 0.0)
        assertEquals(full.runs.size, item.runCount)
        val gpx = (GpxReader.read(Exchange.recordingGpx(full).toByteArray()) as GpxResult.Read).file.lines.single()
        assertEquals(listOf(150, 150, 150), gpx.segments.map { it.size })
        assertEquals(full.runs.flatten().map { it.wallMillis }, gpx.segments.flatten().map { it.t })
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun aWalkLastsAsLongAsItDidThoughThePhonesClockIsSetOrThePhoneRestarted() {
        SessionJournal(file, JournalBatch(10_000, 1024 * 1024)).use { journal ->
            fun add(kind: RecordKind, at: ClockReading) =
                journal.append(SessionRecord(journal.nextSequence, kind, at, "w", fix = if (kind == RecordKind.FIX) PositionFix(-41.0, 173.0, at, "gps", false, 3.25) else null), durable = false)
            add(RecordKind.START, ClockReading("a", 5_000_000_000, 1_790_000_000_000))
            // Two hours back, in the walk. Parts of a millisecond are not lost at each position.
            repeat(4000) { add(RecordKind.FIX, ClockReading("a", 5_000_000_000 + (it + 1) * 1_000_900_000L, 1_789_992_800_000 + it * 1000)) }
            // The clock on the wall is all there is to say how long the phone was off.
            add(RecordKind.PAUSE, ClockReading("b", 70_000_000_000, 1_789_996_860_000))
            add(RecordKind.STOP, ClockReading("b", 80_000_000_000, 1_789_996_870_000))
        }
        val walk = files.summary(file)!!
        assertEquals(1_790_000_000_000, walk.startedMillis)
        assertEquals(4_003_600L + 61_000 + 10_000, walk.endedMillis - walk.startedMillis)
        assertEquals(walk, files.summary(file))
    }

    @Test fun damagedCacheIsDisposableAndNeverRepairsAnIncompleteJournal() {
        record(finish = false)
        val item = files.summary(file)!!
        assertFalse(item.finished)
        val valid = index.readBytes()
        index.writeBytes(valid.also { it[it.lastIndex] = (it.last() + 1).toByte() })
        assertEquals(item, files.summary(file))
        assertFalse(valid.contentEquals(index.readBytes()))
        index.writeBytes(byteArrayOf(42))
        assertEquals(item, files.summary(file))
        file.appendBytes(byteArrayOf(0, 0, 1, 0, 1, 2))
        val truncated = file.readBytes()
        assertThrows(IllegalStateException::class.java) { files.open(item) }
        val changed = files.summary(file)!!
        assertEquals(450, files.open(changed).fixCount)
        assertArrayEquals(truncated, file.readBytes())
        val before = file.lastModified()
        RandomAccessFile(file, "rw").use { it.seek(12); it.write(255) }
        check(file.setLastModified(before))
        val damaged = file.readBytes()
        assertThrows(IllegalStateException::class.java) { files.open(changed) }
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun manySingleFixRunsStaySeparateInABoundedIndexAndOpeningIsCancellable() {
        record(count = 487, run = 1)
        val item = files.summary(file)!!
        assertEquals(487, item.runCount)
        assertEquals(0.0, item.distance, 0.0)
        assertTrue(item.index!!.outline.all { it.size == 1 })
        assertTrue(index.length() in 100..2200)
        assertEquals(item, files.summary(file))
        var calls = 0
        assertThrows(InterruptedException::class.java) { files.open(item) { if (++calls == 2) throw InterruptedException() } }
        assertEquals(487, files.open(item).runs.size)
    }

    @Test fun activeAndFailedDeletesAreProtectedAndRenamesDoNotInvalidateGeometry() = runBlocking {
        record()
        var active: String? = "w"
        val dir = temp.newFolder("library")
        val library = LibraryStore(dir, temp.root, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { active }
        library.rescanWalks().join()
        assertTrue(library.walks.value.isEmpty())
        library.deleteWalk("w").join()
        assertTrue(file.exists())
        active = null
        library.rescanWalks().join()
        val original = index.readBytes()
        library.renameWalk("w", "Tūī Track").join()
        library.rescanWalks().join()
        assertArrayEquals(original, index.readBytes())
        assertEquals("Tūī Track", library.open(library.walks.value.single()).title)
        val other = File(temp.root, "shelved")
        check(file.renameTo(other))
        check(file.mkdir())
        library.deleteWalk("w").join()
        assertEquals(1, library.walks.value.size)
        assertNotNull(library.problem.value)
        assertTrue(index.isFile)
        check(file.delete() && other.renameTo(file))
        library.deleteWalk("w").join()
        assertFalse(file.exists() || index.exists() || File(temp.root, "w.title").exists())
        assertTrue(library.walks.value.isEmpty())
    }

    @Test fun aBrokenRouteFileDoesNotHideGoodWalks() = runBlocking {
        record(14)
        val dir = temp.newFolder("library")
        File(dir, "library.json").writeText("broken")
        val library = LibraryStore(dir, temp.root, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        library.start().join()
        assertTrue(library.readOnly)
        assertEquals(14, library.walks.value.single().fixCount)
        assertFalse(index.exists())
    }
}
