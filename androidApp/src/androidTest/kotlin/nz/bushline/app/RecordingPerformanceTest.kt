package nz.bushline.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.library.RecordingFiles
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.Height
import nz.bushline.shared.tracking.HeightDatum
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.tracking.WalkTrail
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.system.measureNanoTime

/** A fixed eight-hour four-second trace. No real location or Library access. Opt in explicitly. */
@RunWith(AndroidJUnit4::class)
class RecordingPerformanceTest {
    private val id = "b1100001-1111-1010-1101-100000011111"
    private val fixes = 7_200
    private fun clock(i: Int) = ClockReading("android-boot-91", 2_012_304_110_093L + i * 4_000_000_000L, 1_790_000_000_000L + i * 4000)

    private fun records(append: (SessionRecord) -> Unit) {
        var seq = 0L
        append(SessionRecord(seq++, RecordKind.START, clock(0), id))
        for (i in 1..fixes) {
            val time = clock(i)
            if (i % 1_800 == 901) append(SessionRecord(seq++, RecordKind.GAP, time, id, gap = GapReason.LOST_FIX))
            val fix = PositionFix(-41 + i * 0.000036 + i % 37 * 0.0000002, 173.0 + i * 0.0000123 + i % 47 * 0.000001,
                time, "gps", false, 4.25 + i % 4, Height(120.2 + i % 217, HeightDatum.WGS84_ELLIPSOID),
                7.25, 1.27, 34.1, 0.25, 8.5)
            append(SessionRecord(seq++, RecordKind.FIX, time.copy(elapsedNanos = time.elapsedNanos + 13_792_899,
                wallTimeMillis = time.wallTimeMillis + 14), id, fix = fix))
        }
        append(SessionRecord(seq, RecordKind.STOP, clock(fixes + 1), id))
    }

    private fun legacySummary(file: File): RecordingSummary {
        val records = DataInputStream(file.inputStream().buffered()).use { input ->
            buildList {
                while (true) {
                    val length = try { input.readInt() } catch (_: java.io.EOFException) { break }
                    val bytes = ByteArray(length)
                    input.readFully(bytes)
                    check(input.readInt() == SessionJournal.crc(bytes))
                    add(SessionCodec.decode(bytes.toString(Charsets.UTF_8)))
                }
            }
        }
        return RecordingSummary(id, "Walk", records.first().time.wallTimeMillis, records.last().time.wallTimeMillis,
            WalkTrail.of(records).runs(), true).also { it.distance; it.bounds }
    }

    @Test fun timedRecording() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineRecordingPerformance") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "recording-test").toFile()
        try {
            val file = File(dir, "$id.btrack")
            val old = File(dir, "old.json.frames")
            val index = File(dir, "index/$id.bwi")
            val files = RecordingFiles(dir)
            DataOutputStream(old.outputStream().buffered()).use { out ->
                records { record ->
                    val bytes = SessionCodec.encode(record).toByteArray()
                    out.writeInt(bytes.size)
                    out.write(bytes)
                    out.writeInt(SessionJournal.crc(bytes))
                }
            }
            SessionJournal(file, JournalBatch(maxRecords = 16_384, maxBytes = 16 * 1024 * 1024)).use { journal ->
                records { journal.append(it, durable = false) }
            }
            repeat(5) { i ->
                index.delete()
                lateinit var oldRow: RecordingSummary
                lateinit var row: RecordingSummary
                lateinit var opened: RecordingSummary
                val before = measureNanoTime { oldRow = legacySummary(old) }
                val first = measureNanoTime { row = files.summary(file)!! }
                val cached = measureNanoTime { row = files.summary(file)!! }
                val full = measureNanoTime { opened = files.open(row) }
                assertEquals(5, row.runCount)
                assertEquals(fixes, row.fixCount)
                assertEquals(oldRow.distance, row.distance, 0.0)
                assertEquals(oldRow.bounds, row.bounds)
                assertEquals(oldRow, opened)
                Log.i("BushlineRecording", "run=$i old=${old.length()} journal=${file.length()} index=${index.length()} " +
                    "oldMs=${before / 1e6} firstMs=${first / 1e6} cachedMs=${cached / 1e6} fullMs=${full / 1e6}")
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
