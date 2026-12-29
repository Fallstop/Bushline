package nz.bushline.app.tracking

import java.io.File
import java.io.RandomAccessFile
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Test

private fun testSection() = TrackSection(SectionDefinition("route", "v1", "part-a",
    listOf(TrackVertex(-41.0, 173.0), TrackVertex(-41.0, 173.01)), 0.0, 500.0))
private class TestClock(var seconds: Long = 10, var boot: String = "boot-a") : TrackingClock {
    override fun now() = ClockReading(boot, seconds * 1_000_000_000, 1700000000000 + seconds * 1000)
    /** Always walking, for a rest is not recorded. */
    fun fix(accuracy: Double? = 3.0) = PositionFix(-41.0, 173.001 + seconds * 0.00004, now(), "gps", false, accuracy)
}

class RecorderTest {
    private fun directory() = Files.createTempDirectory("bushline-session-test").toFile().apply { deleteOnExit() }

    @Test fun sessionsRemainSeparateAndLateCallbacksCannotResumeTracking() {
        val dir = directory()
        val clock = TestClock()
        val first = RouteSessionRecorder.start(dir, testSection(), clock)
        val token = first.callbackToken()
        assertNotNull(first.accept(clock.fix(), token))
        first.pause()
        clock.seconds++
        assertNull(first.accept(clock.fix(), token))
        first.resume()
        assertNull(first.accept(clock.fix(), token))
        assertNotNull(first.accept(clock.fix(), first.callbackToken()))
        first.stop()
        clock.seconds++
        assertNull(first.accept(clock.fix(), first.callbackToken()))
        first.close()
        val records = mutableListOf<SessionRecord>()
        RouteSessionRecorder.reopen(first.file, clock, onRecord = records::add).use {
            assertEquals(SessionState.STOPPED, it.state)
        }
        assertEquals(2, records.count { it.kind == RecordKind.FIX })
        assertTrue(records.any { it.gap == GapReason.PAUSED })
        val original = first.file.readBytes()
        RouteSessionRecorder.start(dir, testSection(), clock).use { assertNotEquals(first.id, it.id) }
        assertArrayEquals(original, first.file.readBytes())
    }

    @Test fun reopeningActiveSessionRequiresExplicitResumeAndPreservesGaps() {
        val clock = TestClock()
        val first = RouteSessionRecorder.start(directory(), testSection(), clock)
        first.accept(clock.fix(), first.callbackToken())
        clock.seconds++
        first.accept(clock.fix(null), first.callbackToken())
        first.markGap(GapReason.PROVIDER_DISABLED)
        first.close()
        val records = mutableListOf<SessionRecord>()
        RouteSessionRecorder.reopen(first.file, clock).use {
            assertEquals(SessionState.PAUSED, it.state)
            assertNull(it.accept(clock.fix(), it.callbackToken()))
            it.resume()
            clock.seconds++
            it.accept(clock.fix(), it.callbackToken())
            it.stop()
        }
        RouteSessionRecorder.reopen(first.file, clock, onRecord = records::add).close()
        assertEquals(2, records.count { it.kind == RecordKind.FIX })
        assertTrue(records.any { it.gap == GapReason.REJECTED_FIX })
        assertTrue(records.any { it.gap == GapReason.PROCESS_RESTART })
        assertEquals((records.indices).map { it.toLong() }, records.map { it.sequence })
    }

    @Test fun rebootRejectsOldTimebaseAndRecordsExplicitGap() {
        val clock = TestClock()
        val first = RouteSessionRecorder.start(directory(), testSection(), clock)
        val oldFix = clock.fix()
        first.accept(oldFix, first.callbackToken())
        first.close()
        clock.boot = "boot-b"
        clock.seconds = 1
        RouteSessionRecorder.reopen(first.file, clock).use {
            it.resume()
            assertEquals(FixRejection.OTHER_BOOT, it.accept(oldFix, it.callbackToken())!!.rejection)
            assertEquals(ProjectionStatus.MATCHED, it.accept(clock.fix(), it.callbackToken())!!.status)
            it.stop()
        }
        val records = mutableListOf<SessionRecord>()
        RouteSessionRecorder.reopen(first.file, clock, onRecord = records::add).close()
        assertTrue(records.any { it.gap == GapReason.REBOOT })
    }

    @Test fun singleWriterIsEnforcedAndReleased() {
        val clock = TestClock()
        val first = RouteSessionRecorder.start(directory(), testSection(), clock)
        try {
            RouteSessionRecorder.reopen(first.file, clock).close()
            fail("Two simultaneous writers must fail")
        } catch (_: java.nio.channels.OverlappingFileLockException) { }
        first.close()
        RouteSessionRecorder.reopen(first.file, clock).close()
    }

    @Test fun staleOlderCallbacksDoNotWriteAGapIntoAnActiveStream() {
        val clock = TestClock(60)
        val delayed = clock.fix()
        clock.seconds = 100
        val recorder = RouteSessionRecorder.start(directory(), testSection(), clock)
        val token = recorder.callbackToken()
        assertEquals(ProjectionStatus.MATCHED, recorder.accept(clock.fix(), token)!!.status)
        clock.seconds = 101
        assertEquals(FixRejection.OUT_OF_ORDER, recorder.accept(delayed, token)!!.rejection)
        assertEquals(ProjectionStatus.MATCHED, recorder.accept(clock.fix(), token)!!.status)
        recorder.stop()
        recorder.close()
        val records = mutableListOf<SessionRecord>()
        RouteSessionRecorder.reopen(recorder.file, clock, onRecord = records::add).close()
        assertEquals(listOf(RecordKind.START, RecordKind.FIX, RecordKind.FIX, RecordKind.STOP),
            records.map { it.kind })
    }

    @Test fun committedCorruptionFailsClosedWithoutTruncatingEvidence() {
        val clock = TestClock()
        val first = RouteSessionRecorder.start(directory(), testSection(), clock)
        first.close()
        // Flipping a bit always changes the byte; writing a fixed value left it unchanged about 1 run in 256.
        RandomAccessFile(first.file, "rw").use { val at = it.length() - 1; it.seek(at); val b = it.read(); it.seek(at); it.write(b xor 1) }
        val corrupt = first.file.readBytes()
        try { RouteSessionRecorder.reopen(first.file, clock).close(); fail("CRC must fail") }
        catch (_: IllegalStateException) { }
        assertArrayEquals(corrupt, first.file.readBytes())
    }

    @Test fun killedJvmWithIncompleteTailRecoversPriorFixAndAllowsAppend() {
        val dir = directory()
        val paths = mutableSetOf<String>()
        paths += checkNotNull(System.getProperty("java.class.path")).split(File.pathSeparator)
        var loader: ClassLoader? = javaClass.classLoader
        while (loader != null) {
            if (loader is URLClassLoader) paths += loader.urLs.map { File(it.toURI()).path }
            loader = loader.parent
        }
        val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path,
            "-cp", paths.joinToString(File.pathSeparator), CrashWriter::class.java.name, dir.path)
            .redirectErrorStream(true).redirectOutput(File(dir, "child.log")).start()
        assertTrue("Child did not exit", process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(File(dir, "child.log").readText(), 23, process.exitValue())
        val file = dir.listFiles()!!.single { it.extension == "btrack" }
        val records = mutableListOf<SessionRecord>()
        val clock = TestClock(20)
        RouteSessionRecorder.reopen(file, clock, onRecord = records::add).use {
            assertEquals(SessionState.PAUSED, it.state)
            assertEquals(1, records.count { r -> r.kind == RecordKind.FIX })
            it.resume()
            it.accept(clock.fix(), it.callbackToken())
            it.stop()
        }
        records.clear()
        RouteSessionRecorder.reopen(file, clock, onRecord = records::add).close()
        assertEquals(2, records.count { it.kind == RecordKind.FIX })
        assertTrue(records.any { it.gap == GapReason.PROCESS_RESTART })
    }
}

/** A real separate JVM halts without closing either recorder or scheduler. */
object CrashWriter {
    @JvmStatic fun main(args: Array<String>) {
        val clock = TestClock()
        val recorder = RouteSessionRecorder.start(File(args.single()), testSection(), clock, JournalBatch(maxRecords = 1))
        recorder.accept(clock.fix(), recorder.callbackToken())
        RandomAccessFile(recorder.file, "rw").use {
            it.seek(it.length())
            it.writeInt(100)
            it.write(byteArrayOf(1, 2, 3))
            it.fd.sync()
        }
        Runtime.getRuntime().halt(23)
    }
}
