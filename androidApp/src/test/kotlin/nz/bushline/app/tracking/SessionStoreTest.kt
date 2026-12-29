package nz.bushline.app.tracking

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

class SessionStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher())

    private class Clock(var seconds: Long = 100, var boot: String = "boot-a") : TrackingClock {
        override fun now() = ClockReading(boot, seconds * 1_000_000_000, 1_700_000_000_000 + seconds * 1000)
    }
    private val clock = Clock()
    // A 700 m east-west line; 0.001° of longitude is about 84 m here.
    private val section = SectionDefinition("doc:T1", "r1", "part-1",
        (0..8).map { TrackVertex(-41.0, 173.0 + it * 0.001) }, 0.0, 600.0)

    private fun fix(lon: Double, accuracy: Double? = 5.0, mock: Boolean = false) =
        PositionFix(-41.0, lon, clock.now(), "gps", mock, accuracy)

    private fun store(dir: File = temp.root, lossMillis: Long = 60_000) =
        SessionStore(dir, { clock }, scope, Executors.newSingleThreadExecutor().asCoroutineDispatcher(), JournalBatch(maxRecords = 1), lossMillis)

    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }
    private fun SessionStore.until(p: (RecordingUi) -> Boolean) = wait { state.first { it != null && p(it) }!! }

    private fun started(s: SessionStore): Long {
        s.prepare(section, "Test Track")
        return wait { s.startPrepared() }!!
    }

    @Test fun liveTrailKeepsOnlyRecordedRunsAndCanRecoverFromAnImplausibleProjection() {
        val s = store()
        val token = started(s)
        fun record(lon: Double, lat: Double = -41.0): RecordingUi {
            clock.seconds += 4
            wait { s.accept(fix(lon).copy(latitude = lat), token).join() }
            return requireNotNull(s.state.value)
        }
        record(173.001)
        val away = record(173.0011, -41.002)
        assertEquals(ProjectionStatus.OFF_ROUTE, away.status)
        assertEquals(222.0, FollowStatusRules.of(away, clock.now()).away!!, 2.0)
        assertNull(FollowStatusRules.of(away, clock.now().copy(elapsedNanos = clock.now().elapsedNanos + 31_000_000_000)).away)
        val jump = record(173.006)
        assertEquals(ProjectionStatus.DISCONTINUITY, jump.status)
        wait { s.reanchor("other").join() }
        assertFalse(s.state.value!!.awaitingFix)
        wait { s.reanchor(jump.sessionId).join() }
        assertTrue(s.state.value!!.awaitingFix)
        assertNull(s.state.value!!.status)
        val back = record(173.0061)
        assertEquals(ProjectionStatus.MATCHED, back.status)
        assertEquals(jump.walkedMetres, back.walkedMetres, 0.01)
        assertEquals(listOf(1, 1, 1, 1), back.trail.map { it.size })
        assertEquals(0.0, back.walkedMetres, 0.01)
        wait { s.closeForTest() }
        val resumed = store()
        wait { resumed.recover().join() }
        val ui = resumed.until { it.recovered }
        assertEquals(back.trail, ui.trail)
        assertEquals(back.walkedMetres, ui.walkedMetres, 0.01)
        wait { resumed.stop() }
    }

    @Test fun aDetourOfMinutesIsMatchedAgainAndARecoveredWalkHasTheSameProgress() {
        val s = store()
        var token = started(s)
        fun SessionStore.record(lon: Double, lat: Double = -41.0): RecordingUi {
            clock.seconds += 5
            wait { accept(fix(lon).copy(latitude = lat), token).join() }
            return requireNotNull(state.value)
        }
        s.record(173.001)
        repeat(36) { assertEquals(ProjectionStatus.OFF_ROUTE, s.record(173.0015, -40.9994).status) }
        val back = s.record(173.0025)
        assertEquals("On the track · 390 m left", FollowText.notification(back, clock.now()).second)
        wait { s.closeForTest() }

        val again = store()
        again.recover()
        val recovered = again.until { it.recovered }
        assertEquals(back.lastAccepted, recovered.lastAccepted)
        assertEquals(back.status, recovered.status)
        clock.seconds += 600
        token = wait { again.resume() }!!
        assertEquals("On the track · 340 m left", FollowText.notification(again.record(173.003), clock.now()).second)
        wait { again.stop() }
    }

    @Test fun matchedFixesAdvanceAndOldTokensAreIgnoredAfterPause() {
        val s = store()
        val token = started(s)
        clock.seconds++
        s.accept(fix(173.002), token)
        val first = s.until { it.fixCount == 1 }
        assertEquals(ProjectionStatus.MATCHED, first.status)
        assertEquals(168.0, first.lastAccepted!!.sectionTravelledMetres, 2.0)
        wait { s.pause() }
        clock.seconds++
        s.accept(fix(173.003), token)
        val resumed = wait { s.resume() }!!
        assertNotEquals(token, resumed)
        clock.seconds++
        s.accept(fix(173.0035), token)
        s.accept(fix(173.004), resumed)
        val after = s.until { it.fixCount == 2 }
        assertEquals(SessionState.ACTIVE, after.state)
        assertEquals(336.0, after.lastAccepted!!.sectionTravelledMetres, 3.0)
    }

    @Test fun mockAndInaccurateFixesAreRejectedWithoutProgress() {
        val s = store()
        val token = started(s)
        clock.seconds++
        s.accept(fix(173.002, mock = true), token)
        assertEquals(FixRejection.MOCK, s.until { it.rejection != null }.rejection)
        clock.seconds++
        s.accept(fix(173.002, accuracy = 80.0), token)
        val ui = s.until { it.rejection == FixRejection.POOR_ACCURACY }
        assertEquals(0, ui.fixCount)
        assertNull(ui.lastAccepted)
    }

    @Test fun recordingRecoveredAfterProcessDeathIsPausedWithAGapAndNoInventedContinuity() {
        val first = store()
        val token = started(first)
        clock.seconds++
        first.accept(fix(173.002), token)
        first.until { it.fixCount == 1 }
        wait { first.closeForTest() } // process dies: no stop is recorded

        clock.seconds += 600
        val second = store()
        second.recover()
        val ui = second.until { it.recovered }
        assertEquals(SessionState.PAUSED, ui.state)
        assertEquals(GapReason.PROCESS_RESTART, ui.lastGap)
        assertEquals(1, ui.fixCount)
        assertEquals("Test Track", ui.title)
        assertEquals(168.0, ui.lastAccepted!!.sectionTravelledMetres, 2.0)
        assertNull("resume is explicit", second.state.value?.takeIf { it.state == SessionState.ACTIVE })

        val token2 = wait { second.resume() }!!
        clock.seconds++
        second.accept(fix(173.005), token2)
        second.until { it.fixCount == 2 }
        wait { second.stop() }
        val kinds = mutableListOf<SessionRecord>()
        val file = temp.root.listFiles()!!.single { it.name.endsWith(".btrack") }
        RouteSessionRecorder.reopen(file, clock, onRecord = kinds::add).close()
        val order = kinds.map { it.kind }
        assertEquals(listOf(RecordKind.START, RecordKind.FIX, RecordKind.GAP, RecordKind.PAUSE, RecordKind.RESUME, RecordKind.FIX, RecordKind.STOP), order)
        assertEquals(GapReason.PROCESS_RESTART, kinds[2].gap)

        val third = store()
        third.recover()
        Thread.sleep(200)
        assertNull("a stopped session is not recovered", third.state.value)
    }

    @Test fun recoveryIsSettledWhateverItFinds() {
        val none = store()
        assertFalse(none.settled.isCompleted)
        none.recover()
        wait { none.settled.join() }
        assertNull(none.state.value)

        File(temp.root, "bad.btrack").writeText("not a journal")
        File(temp.root, "current").writeText("bad.btrack\nWalk")
        val bad = store()
        bad.recover()
        wait { bad.settled.join() }
        assertNull(bad.state.value)

        val first = store()
        started(first)
        wait { first.closeForTest() }
        val again = store()
        again.recover()
        wait { again.settled.join() }
        assertTrue(again.state.value!!.recovered)
        wait { again.stop() }
    }

    @Test fun runsHaveTheTimesOfTheWalkUnderWay() {
        val s = store()
        assertTrue(wait { s.runs() }.isEmpty())
        var token = started(s)
        fun record(lon: Double) { clock.seconds += 4; wait { s.accept(fix(lon), token).join() } }
        record(173.001)
        record(173.0011)
        wait { s.pause() }
        token = wait { s.resume() }!!
        record(173.0012)
        val runs = wait { s.runs() }
        assertEquals(listOf(2, 1), runs.map { it.size })
        assertEquals(4_000L, runs[0][1].wallMillis - runs[0][0].wallMillis)
        wait { s.stop() }
        assertTrue(wait { s.runs() }.isEmpty())
    }

    @Test fun rebootIsRecordedAsRebootNotRestart() {
        val first = store()
        started(first)
        wait { first.closeForTest() }
        clock.boot = "boot-b"
        val second = store()
        second.recover()
        assertEquals(GapReason.REBOOT, second.until { it.recovered }.lastGap)
    }

    @Test fun silenceAfterAFixRecordsLostFix() {
        val s = store(lossMillis = 150)
        val token = started(s)
        clock.seconds++
        s.accept(fix(173.002), token)
        assertEquals(GapReason.LOST_FIX, s.until { it.lastGap == GapReason.LOST_FIX }.lastGap)
        clock.seconds++
        s.accept(fix(173.0025), token)
        assertNull(s.until { it.fixCount == 2 }.lastGap)
    }

    @Test fun pointerOnlyNamesFilesInsideTheRecordingDirectory() {
        File(temp.root, "current").writeText("../escape.btrack\nX")
        val s = store()
        s.recover()
        Thread.sleep(200)
        assertNull(s.state.value)
        assertFalse(File(temp.root, "current").exists())
    }

    @Test fun failedPauseStaysStoppedAndCanBeDismissedThenStartedAgain() {
        val s = store()
        started(s)
        s.breakJournal()
        wait { s.pause() }
        val failed = s.state.value!!
        assertEquals(SessionState.STOPPED, failed.state)
        assertNotNull(failed.problem)
        assertNull(wait { s.resume() })
        assertFalse(File(temp.root, "current").exists())
        wait { s.dismiss().join() }
        assertNull(s.state.value)
        started(s)
        assertEquals(SessionState.ACTIVE, s.state.value!!.state)
        wait { s.stop() }
    }

    @Test fun resumeRecoveryAndGapsNeverLeaveAnOldMatchTrusted() {
        val s = store()
        val token = started(s)
        clock.seconds++
        s.accept(fix(173.002), token)
        val matched = s.until { it.fixCount == 1 }
        assertTrue(FollowStatusRules.of(matched, clock.now()).trusted)

        s.markGap(GapReason.PROVIDER_DISABLED)
        val gap = s.until { it.lastGap == GapReason.PROVIDER_DISABLED }
        assertEquals("Location off · last matched 430 m left", FollowText.notification(gap, clock.now()).second)

        wait { s.pause() }
        val resumed = wait { s.resume() }!!
        val waiting = s.state.value!!
        assertEquals("Finding your position · last matched 430 m left", FollowText.notification(waiting, clock.now()).second)
        clock.seconds++
        s.accept(fix(173.003), resumed)
        assertTrue(FollowStatusRules.of(s.until { it.fixCount == 2 }, clock.now()).trusted)
        wait { s.closeForTest() }

        val recovered = store().also { it.recover() }.until { it.recovered }
        assertEquals("Recording paused · Test Track" to "Paused · last matched 340 m left", FollowText.notification(recovered, clock.now()))
    }
}

/** Closes the real backing file, to exercise an IO failure without a production test hook. */
internal fun SessionStore.breakJournal() {
    val recorder = SessionStore::class.java.getDeclaredField("recorder").apply { isAccessible = true }.get(this)!!
    val journal = RouteSessionRecorder::class.java.getDeclaredField("journal").apply { isAccessible = true }.get(recorder)!!
    val file = SessionJournal::class.java.getDeclaredField("io").apply { isAccessible = true }.get(journal) as java.io.RandomAccessFile
    file.close()
}
