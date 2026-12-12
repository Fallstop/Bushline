package nz.bushline.app.tracking

import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.random.Random

class JournalFramesTest {
    private fun time(second: Int, boot: String = "first") =
        ClockReading(boot, second * 1_000_000_000L, 1_790_000_000_000L + second * 1000L)
    private val start = SessionRecord(0, RecordKind.START, time(0), "trip")
    private val fix = SessionRecord(1, RecordKind.FIX, time(1), "trip",
        fix = PositionFix(-0.0, 174.98765432100007, time(1), "gps", false, 4.15))

    private fun framed(vararg payloads: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).use { out ->
            for (payload in payloads) {
                out.writeInt(payload.size)
                out.write(payload)
                out.writeInt(SessionJournal.crc(payload))
            }
        }
    }.toByteArray()

    private fun read(bytes: ByteArray): List<SessionRecord> = buildList {
        val good = JournalFrames().read(bytes.inputStream(), bytes.size.toLong()) { add(it) }
        assertEquals(bytes.size.toLong(), good)
    }

    @Test fun allFieldsIncludingBothClocksAndMatchedElevationSurviveMixedFrames() {
        val rng = Random(2)
        val rows = buildList {
            add(start)
            repeat(250) { i ->
                if (i == 100) {
                    add(SessionRecord(size.toLong(), RecordKind.PAUSE, time(i), "trip"))
                    add(SessionRecord(size.toLong(), RecordKind.RESUME, time(i, "next"), "trip"))
                }
                val at = time(i + 1, if (i >= 100) "next" else "first")
                val locationAt = if (i % 5 == 0) at else at.copy(elapsedNanos = at.elapsedNanos - 1, wallTimeMillis = at.wallTimeMillis - 3)
                val position = PositionFix(-42.123456789123445, 174.99999998, locationAt,
                    listOf("gps", "fused", "network", "custom source").random(rng), i % 7 == 0,
                    if (i % 9 == 0) null else 3.25,
                    if (i % 3 == 0) null else Height(-2.000000001, HeightDatum.entries.random(rng)),
                    if (i % 3 == 0) null else 2.025, if (i % 4 == 0) null else 1.9543,
                    if (i % 10 == 0) null else -0.0, if (i % 15 == 0) null else 0.7, if (i % 5 == 0) null else 0.99)
                val progress = if (i % 4 == 0) null else ProgressCandidate(15.123, 4.2341, 912.31, 2.222,
                    243, 0.217, -41.20014, 173.12102, if (i % 11 == 0) null else Height(232.1, HeightDatum.entries.random(rng)))
                add(SessionRecord(size.toLong(), RecordKind.FIX, at, "trip", fix = position, progress = progress,
                    projectionStatus = if (i % 5 == 0) null else ProjectionStatus.entries.random(rng)))
            }
            add(SessionRecord(size.toLong(), RecordKind.STOP, time(300, "next"), "trip"))
        }
        val codec = JournalFrames()
        val payloads = rows.map(codec::encode)
        assertTrue(payloads.count { it[0].toInt() == 'B'.code } > 150)
        assertEquals(rows, read(framed(*payloads.toTypedArray())))
        val legacy = rows.map { SessionCodec.encode(it).toByteArray() }
        assertEquals(rows, read(framed(*legacy.toTypedArray())))
        assertTrue(payloads.sumOf { it.size } * 2 < legacy.sumOf { it.size })
    }

    @Test fun aLongFollowHeaderIsSelfContainedAndCanBeSkippedWhenOpeningTheWalk() {
        val vertices = List(100_000) { TrackVertex((-420000000 + it) / 1e7, (1740000000 + it % 29) / 1e7) }
        val section = SectionDefinition("route:1", "1", "part-1", vertices, 50.25, 918.75, TravelDirection.REVERSE,
            listOf(SectionMark(40.75, 80.0, true, false), SectionMark(82.25, 110.9, true, true)))
        val row = start.copy(section = section, fixPolicy = FixPolicy())
        val codec = JournalFrames()
        val payload = codec.encode(row)
        assertEquals("BSC1", String(payload, 0, 4))
        assertTrue(payload.size < 220_000)
        val bytes = framed(payload, codec.encode(fix))
        val replay = read(bytes)
        assertEquals(listOf(row, fix), replay)
        assertEquals(868.5, TrackSection(replay.first().section!!).lengthMetres, 0.0)
        fun walkOnly(data: ByteArray): List<SessionRecord> = buildList {
            JournalFrames().read(data.inputStream(), data.size.toLong(), includeSection = false) { add(it) }
        }
        assertEquals(listOf(start.copy(fixPolicy = row.fixPolicy), fix), walkOnly(bytes))
        assertTrue(walkOnly(bytes.copyOf(payload.size)).isEmpty())
        assertThrows(IllegalStateException::class.java) { walkOnly(bytes.clone().apply { this[payload.size - 10]++ }) }
        for (bad in listOf(payload + 0.toByte(), payload.clone().apply { this[3]++ },
            payload.clone().apply { this[4] = Byte.MAX_VALUE }, payload.copyOf(payload.size - 1))
        ) {
            assertThrows(RuntimeException::class.java) { read(framed(bad)) }
            assertThrows(RuntimeException::class.java) { walkOnly(framed(bad)) }
        }
        val elevated = row.copy(section = section.copy(vertices = vertices.take(150).map {
            it.copy(elevation = Height(87.5, HeightDatum.NZVD2016))
        }))
        val json = codec.encode(elevated)
        assertEquals('{'.code.toByte(), json[0])
        assertEquals(elevated, read(framed(json)).single())
    }

    @Test fun evenAnAllEscapesHeaderWithEveryStepMarkedFitsTheJournal() {
        val points = List(SectionFrame.MAX_VERTICES) {
            TrackVertex(-41.00000000012345 + it / 1e7, if (it == 0) -0.0 else .000000000057)
        }
        val marks = List(points.lastIndex) { SectionMark(it / 100.0, (it + 1) / 100.0, it % 2 == 1, true) }
        val record = start.copy(section = SectionDefinition("walk:1", "1", "part-1", points, 0.0, 10.0, marks = marks))
        val payload = JournalFrames().encode(record)
        assertTrue(payload.size < SessionJournal.MAX_RECORD_BYTES)
        assertEquals(record, read(framed(payload)).single())
    }

    @Test fun unsupportedRecordsStaySelfContainedAndTheReaderRejectsCorruption() {
        val codec = JournalFrames()
        val header = codec.encode(start)
        val second = codec.encode(fix)
        assertEquals(listOf(start, fix), read(framed(header, second)))
        assertTrue(second.size < 65)
        for (row in listOf(fix.copy(sessionId = "different"), fix.copy(time = time(3, "other")), fix.copy(gap = GapReason.REBOOT))) {
            val payload = codec.encode(row)
            assertEquals('{'.code.toByte(), payload[0])
            assertEquals(listOf(start, row), read(framed(header, payload)))
        }
        assertThrows(IllegalStateException::class.java) { read(framed(second)) }
        assertThrows(IllegalStateException::class.java) { read(framed(header, second + 1.toByte())) }
        assertThrows(IllegalStateException::class.java) { read(framed(header, codec.encode(fix.copy(sequence = 4)))) }
        assertThrows(IllegalStateException::class.java) { read(framed(header, second.copyOf().apply { this[3] = 99 })) }
        assertThrows(IllegalStateException::class.java) { read(framed(header, second).apply { this[lastIndex - 5] = 12 }) }
        for (n in 1..second.size + 7) {
            val partial = framed(header, second).let { it.copyOf(it.size - n) }
            val good = JournalFrames().read(partial.inputStream(), partial.size.toLong()) { assertEquals(start, it) }
            assertEquals(header.size + 8L, good)
        }
    }
}
