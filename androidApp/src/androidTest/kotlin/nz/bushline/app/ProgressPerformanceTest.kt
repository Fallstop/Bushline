package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.tracking.JournalFrames
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.math.round
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.ProjectionStatus
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SectionProgress
import nz.bushline.shared.tracking.TrackSection
import nz.bushline.shared.tracking.TrackVertex
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sin
import kotlin.system.measureNanoTime

/** A stationary phone can exercise actual projection code without reading or mocking GPS. */
@RunWith(AndroidJUnit4::class)
class ProgressPerformanceTest {
    @Test fun positionUpdates() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineProgressPerformance") == "true")
        for (n in listOf(2_000, 20_000, 100_000)) {
            val line = List(n) { i -> TrackVertex(-41.0 + 0.000015*i, 173.3 + 0.00018*sin(i/24.0)) }
            val def = SectionDefinition("test", "1", "part", line, 0.0, Polyline.length(line.map { it.point }))
            val start = System.nanoTime()
            val search = SectionProgress(TrackSection(def))
            val init = System.nanoTime() - start
            val positions = List(60) { i ->
                val p = line[n*3/4 + i*3]
                val time = ClockReading("test", 4_000_000_000L*i, 1_790_000_000_000L + i*4000)
                PositionFix(p.latitude, p.longitude + 0.00002*sin(i*0.7), time, "synthetic", false, 6.0)
            }
            val times = LongArray(positions.size)
            fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: 0
            repeat(5) { run ->
                search.resetContinuity()
                var digest = 0L
                val before = allocated()
                positions.forEachIndexed { i, p ->
                    times[i] = measureNanoTime {
                        val result = search.update(p, p.time)
                        assertEquals(ProjectionStatus.MATCHED,result.status)
                        digest = digest * 31 + requireNotNull(result.accepted).remainingMetres.toBits()
                    }
                }
                val bytes = (allocated() - before) / positions.size
                times.sort()
                Log.i("BushlineProgress", "n=$n run=$run medianUs=${times[30]/1e3} p95Us=${times[56]/1e3} " +
                    "initUs=${init/1e3} bytesPerFix=$bytes hash=$digest")
            }
        }
    }

    @Test fun longFollowHeaderAndPreview() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineProgressPerformance") == "true")
        val points = List(100_000) { i ->
            val lon = 173.3 + .0018 * sin(i / 128.0)
            TrackVertex((-410_000_000 + 15 * i) / 1e7, if (i % 16 == 0) lon else round(lon * 1e7) / 1e7)
        }
        val def = SectionDefinition("test", "1", "part", points, 0.0, Polyline.length(points.map { it.point }))
        val start = SessionRecord(0, RecordKind.START, ClockReading("test", 1, 1), "walk", def)
        val json = SessionCodec.encode(start).toByteArray().size
        val raw = AlidadeStyle.sectionGeoJson(listOf(SectionChoice.Stroke(points.map { it.point }))).length
        repeat(5) { run ->
            val payload: ByteArray
            val encode = measureNanoTime { payload = JournalFrames().encode(start) }
            val bytes = ByteArrayOutputStream().apply {
                DataOutputStream(this).use { out ->
                    out.writeInt(payload.size)
                    out.write(payload)
                    out.writeInt(SessionJournal.crc(payload))
                }
            }.toByteArray()
            fun read(full: Boolean): SessionRecord {
                var row: SessionRecord? = null
                JournalFrames().read(bytes.inputStream(), bytes.size.toLong(), includeSection = full) { row = it }
                return requireNotNull(row)
            }
            val result: SessionRecord
            val decode = measureNanoTime { result = read(true) }
            assertEquals(start, result)
            val skip = measureNanoTime { check(read(false).section == null) }
            val drawing: SectionChoice.Drawing
            val prepare = measureNanoTime { drawing = SectionChoice.Drawing(def) }
            val preview: String
            val draw = measureNanoTime { preview = AlidadeStyle.sectionGeoJson(drawing.strokes(def)) }
            Log.i("BushlineProgress", "header run=$run json=$json bytes=${payload.size} encodeUs=${encode/1e3} " +
                "decodeUs=${decode/1e3} skipUs=${skip/1e3} raw=$raw display=${preview.length} " +
                "prepareUs=${prepare/1e3} drawUs=${draw/1e3}")
        }
    }
}
