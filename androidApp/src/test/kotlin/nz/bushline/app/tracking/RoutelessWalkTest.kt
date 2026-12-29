package nz.bushline.app.tracking

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

/** A walk recorded with no route: same journal, same quality rules, no progress, and read back as an ordinary Walk. */
class RoutelessWalkTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher())

    private class Clock(var seconds: Long = 100, var boot: String = "boot-a") : TrackingClock {
        override fun now() = ClockReading(boot, seconds * 1_000_000_000, 1_790_000_000_000 + seconds * 1000)
    }
    private val clock = Clock()
    private val dir by lazy { temp.newFolder("recordings") }

    // 0.001° of longitude is about 84 m at 41° S.
    private fun fix(lon: Double, accuracy: Double? = 5.0) = PositionFix(-41.0, lon, clock.now(), "gps", false, accuracy)
    private fun store(lossMillis: Long = 60_000) =
        SessionStore(dir, { clock }, scope, Executors.newSingleThreadExecutor().asCoroutineDispatcher(), JournalBatch(maxRecords = 1), lossMillis)
    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }
    private fun SessionStore.until(p: (RecordingUi) -> Boolean) = wait { state.first { it != null && p(it) }!! }
    private fun records(file: File) = mutableListOf<SessionRecord>().also { RouteSessionRecorder.reopen(file, clock, onRecord = it::add).close() }
    private fun library() = LibraryStore(temp.newFolder(), dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        .also { runBlocking { it.rescanWalks().join() } }

    @Test fun aSpikeInGoodLookingGpsPositionsIsSavedButNotWalked() {
        val s = store()
        s.prepareWalk("Jump")
        val token = wait { s.startPrepared() }!!
        // The middle fix claims to be 84 m away just one second later.
        for (lon in listOf(173.0, 173.0001, 173.0011, 173.0001, 173.0002)) {
            clock.seconds++
            wait { s.accept(fix(lon), token).join() }
        }
        val live = s.state.value!!
        assertEquals(5, live.fixCount)
        assertEquals(listOf(2, 1, 2), live.trail.map { it.size })
        assertEquals(16.8, live.walkedMetres, 0.1)
        wait { s.stop() }
        val saved = library().walks.value.single()
        assertEquals(5, saved.fixCount)
        assertEquals(live.trail, saved.lines)
        assertEquals(live.walkedMetres, saved.distance, 1e-6)
    }

    @Test fun aWalkCutShortAndNotCarriedOnEndsWithItsLastPosition() {
        for (boot in listOf("boot-a", "boot-b")) for (resumes in listOf(false, true)) {
            val first = store()
            first.prepareWalk("Cut")
            val token = wait { first.startPrepared() }!!
            for (lon in listOf(173.0, 173.0005, 173.001)) { clock.seconds += 20; wait { first.accept(fix(lon), token).join() } }
            wait { first.closeForTest() }
            clock.boot = boot
            clock.seconds += 40_000
            // Opened twice before it is ended.
            store().run { recover(); until { it.recovered }; wait { closeForTest() } }
            clock.seconds += 600
            val s = store()
            s.recover()
            val ui = s.until { it.recovered }
            assertEquals(60_000L, FollowText.elapsedMillis(ui, clock.now(), clock.now().wallTimeMillis))
            if (resumes) wait { s.resume() }
            clock.seconds += 10
            val elapsed = FollowText.elapsedMillis(s.state.value!!, clock.now(), clock.now().wallTimeMillis)
            wait { s.stop() }
            val saved = library().walks.value.single()
            assertEquals(elapsed, saved.endedMillis - saved.startedMillis)
            assertEquals(if (resumes) 40_670_000L else 60_000L, elapsed)
            assertTrue(saved.finished)
            dir.listFiles()!!.forEach { it.delete() }
            clock.boot = "boot-a"
        }
    }

    @Test fun aWalkEndedInTheOrdinaryWayKeepsTheTimeAfterItsLastPosition() {
        val s = store()
        s.prepareWalk("Whole")
        val token = wait { s.startPrepared() }!!
        clock.seconds += 20
        wait { s.accept(fix(173.0), token).join() }
        clock.seconds += 100
        wait { s.pause() }
        clock.seconds += 600
        wait { s.stop() }
        assertEquals(720_000L, library().walks.value.single().let { it.endedMillis - it.startedMillis })
    }

    @Test fun recorderJournalsAWalkWithNoSectionOrProgress() {
        val r = RouteSessionRecorder.start(dir, null, clock)
        assertNull(r.section)
        clock.seconds++
        val first = r.accept(fix(173.0), r.callbackToken())!!
        assertTrue(first.recorded)
        assertNull("nothing to match against", first.status)
        assertNull(first.accepted)
        clock.seconds++
        assertEquals(FixRejection.POOR_ACCURACY, r.accept(fix(173.001, accuracy = 90.0), r.callbackToken())!!.rejection)
        val old = r.callbackToken()
        r.pause()
        assertNull("a late fix from before the pause", r.accept(fix(173.002), old))
        r.resume()
        clock.seconds++
        assertTrue(r.accept(fix(173.003), r.callbackToken())!!.recorded)
        r.markGap(GapReason.PROVIDER_DISABLED)
        r.stop()
        r.close()

        val read = records(r.file)
        val start = read.first()
        assertEquals(RecordKind.START, start.kind)
        assertNull(start.section)
        assertNull(start.progressPolicy)
        assertNotNull(start.fixPolicy)
        assertTrue(read.filter { it.kind == RecordKind.FIX }.all { it.progress == null && it.projectionStatus == null })
        assertEquals(listOf(RecordKind.START, RecordKind.FIX, RecordKind.GAP, RecordKind.PAUSE, RecordKind.RESUME, RecordKind.FIX, RecordKind.GAP, RecordKind.STOP),
            read.map { it.kind })
    }

    @Test fun anUnfinishedWalkReopensPausedWithAGap() {
        val r = RouteSessionRecorder.start(dir, null, clock)
        r.accept(fix(173.0), r.callbackToken())
        r.close()
        RouteSessionRecorder.reopen(r.file, clock).use {
            assertEquals(SessionState.PAUSED, it.state)
            assertNull(it.section)
            it.resume()
            clock.seconds++
            assertTrue(it.accept(fix(173.001), it.callbackToken())!!.recorded)
            it.stop()
        }
        assertTrue(records(r.file).any { it.gap == GapReason.PROCESS_RESTART })
    }

    @Test fun storeMeasuresTheWalkAsTheLibraryWillAndNamesItFromWhereItBegan() {
        val s = store()
        s.prepareWalk("Walk, Tue 10 Nov") { p -> if (p.lon < 173.0005) "Walk near Test Hut" else null }
        val token = wait { s.startPrepared() }!!
        val started = s.state.value!!
        assertFalse(started.following)
        assertEquals("Walk, Tue 10 Nov", started.title)
        assertEquals(clock.now(), started.started)
        assertEquals("Finding your position", FollowStatusRules.of(started, clock.now()).label)

        clock.seconds++
        s.accept(fix(173.000), token)
        clock.seconds += 10
        s.accept(fix(173.001), token)
        val two = s.until { it.fixCount == 2 && it.title == "Walk near Test Hut" }
        assertEquals(84.0, two.walkedMetres, 1.0)
        assertEquals(FollowStatus("Recording", true, FollowTone.GOOD), FollowStatusRules.of(two, clock.now()))
        assertNull(two.status)
        assertNull(two.lastAccepted)
        val id = two.sessionId
        assertEquals("Walk near Test Hut", File(dir, "$id.title").readText())

        // Lost for a while: the next position starts a new run, and the jump is not walked.
        s.markGap(GapReason.LOST_FIX)
        s.until { it.lastGap == GapReason.LOST_FIX }
        clock.seconds += 60
        s.accept(fix(173.010), token)
        clock.seconds += 10
        s.accept(fix(173.011), token)
        val afterGap = s.until { it.fixCount == 4 }
        assertEquals(2, afterGap.trail.size)
        assertEquals(168.0, afterGap.walkedMetres, 2.0)

        wait { s.pause() }
        assertEquals("Recording paused · Walk near Test Hut" to "Paused · 160 m walked", FollowText.notification(s.state.value!!, clock.now()))
        val resumed = wait { s.resume() }!!
        clock.seconds++
        s.accept(fix(173.020), resumed)
        s.until { it.fixCount == 5 }
        wait { s.stop() }
        val ended = s.state.value!!
        assertEquals(SessionState.STOPPED, ended.state)
        assertEquals("Ended", FollowStatusRules.of(ended, clock.now()).label)

        val walk = library().walks.value.single()
        assertEquals(id, walk.id)
        assertEquals("Walk near Test Hut", walk.title)
        assertTrue(walk.finished)
        assertEquals(ended.trail.size, walk.runs.size)
        assertEquals(ended.walkedMetres, walk.distance, 1e-6)
        assertEquals(5, walk.fixCount)
    }

    @Test fun aRecoveredWalkKeepsItsDistanceAndNeverBridgesTheTimeItWasClosed() {
        val first = store()
        first.prepareWalk("Walk, Tue 10 Nov")
        val token = wait { first.startPrepared() }!!
        clock.seconds++
        first.accept(fix(173.000), token)
        clock.seconds += 10
        first.accept(fix(173.001), token)
        first.until { it.fixCount == 2 }
        wait { first.closeForTest() }

        clock.seconds += 600
        val second = store()
        second.recover()
        val ui = second.until { it.recovered }
        assertEquals(SessionState.PAUSED, ui.state)
        assertFalse(ui.following)
        assertEquals("Walk, Tue 10 Nov", ui.title)
        assertEquals(84.0, ui.walkedMetres, 1.0)
        assertEquals(ClockReading("boot-a", 100_000_000_000, 1_790_000_100_000), ui.started)

        val token2 = wait { second.resume() }!!
        clock.seconds++
        second.accept(fix(173.050), token2)
        clock.seconds += 10
        second.accept(fix(173.051), token2)
        val after = second.until { it.fixCount == 4 }
        assertEquals("two runs, nothing walked across the closed time", 2, after.trail.size)
        assertEquals(168.0, after.walkedMetres, 2.0)
        wait { second.stop() }
        assertEquals(after.walkedMetres, library().walks.value.single().distance, 1e-6)
    }

    @Test fun followedAndRoutelessWalksReadBackSideBySide() {
        val section = SectionDefinition("doc:T", "r", "part-1", (0..4).map { TrackVertex(-41.0, 173.0 + it * 0.001) }, 0.0, 330.0)
        RouteSessionRecorder.start(dir, TrackSection(section), clock).use { r ->
            clock.seconds++
            assertEquals(ProjectionStatus.MATCHED, r.accept(fix(173.001), r.callbackToken())!!.status)
            r.stop()
        }
        RouteSessionRecorder.start(dir, null, clock).use { r ->
            clock.seconds++
            r.accept(fix(173.002), r.callbackToken())
            r.stop()
        }
        val walks = library().walks.value
        assertEquals(2, walks.size)
        assertTrue(walks.all { it.finished && it.fixCount == 1 })
    }

    @Test fun afterResumeThePositionFromBeforeThePauseIsNotTakenAsCurrent() {
        val s = store()
        s.prepareWalk("Walk, Tue 10 Nov")
        val token = wait { s.startPrepared() }!!
        clock.seconds++
        s.accept(fix(173.0), token)
        assertEquals("Recording", FollowStatusRules.of(s.until { it.fixCount == 1 }, clock.now()).label)
        wait { s.pause() }
        clock.seconds += 5
        val resumed = wait { s.resume() }!!
        val waiting = s.state.value!!
        // Five seconds on, the old position is still young; it must not read as "Recording" for this run.
        assertEquals(FollowStatus("Finding your position", false, FollowTone.NEUTRAL), FollowStatusRules.of(waiting, clock.now()))
        assertNull(FollowStatusRules.nanosUntilStale(waiting, clock.now()))
        clock.seconds += 60
        assertEquals("not a warning either, after a long pause", "Finding your position", FollowStatusRules.of(waiting, clock.now()).label)
        s.accept(fix(173.001), resumed)
        assertEquals("Recording", FollowStatusRules.of(s.until { it.fixCount == 2 }, clock.now()).label)
        wait { s.stop() }
    }

    @Test fun aLateSecondStartNeitherEndsTheWalkNorBeginsAnEmptyOne() {
        val s = store()
        s.prepareWalk("Walk A")
        val token = wait { s.startPrepared() }!!
        s.prepareWalk("Walk B")
        assertNull(wait { s.startPrepared() })
        clock.seconds++
        s.accept(fix(173.0), token)
        val ui = s.until { it.fixCount == 1 }
        assertEquals("Walk A", ui.title)
        assertEquals(SessionState.ACTIVE, ui.state)
        assertEquals(1, dir.listFiles { f -> f.extension == "btrack" }!!.size)
        wait { s.stop() }
    }

    @Test fun aWalkThatCouldNotBeginLeavesNothingBehindAndTheNextOneStarts() {
        val s = store()
        val blocker = File(dir, "current~tmp").apply { mkdirs() } // the pointer can't be written
        s.prepareWalk("Walk A")
        assertNull(wait { s.startPrepared() })
        assertNotNull(s.state.value!!.problem)
        assertEquals(emptyList<String>(), dir.list()!!.filter { it.endsWith(".btrack") || it.endsWith(".title") })
        blocker.delete()
        wait { s.dismiss().join() }
        assertNull(s.state.value)
        s.prepareWalk("Walk B")
        assertNotNull(wait { s.startPrepared() })
        assertEquals("Walk B", s.state.value!!.title)
        wait { s.stop() }
    }

    @Test fun aRecoveredPausedWalkIsKeptWhenAnotherStartIsAsked() {
        val first = store()
        first.prepareWalk("Walk A")
        val token = wait { first.startPrepared() }!!
        clock.seconds++
        first.accept(fix(173.0), token)
        first.until { it.fixCount == 1 }
        wait { first.closeForTest() }
        val second = store()
        second.recover()
        val paused = second.until { it.recovered }
        val journal = dir.listFiles { f -> f.extension == "btrack" }!!.single()
        val before = journal.readBytes()
        second.prepareWalk("Walk B")
        assertNull(wait { second.startPrepared() })
        assertArrayEquals(before, journal.readBytes())
        assertEquals(paused, second.state.value)
        assertNotNull(wait { second.resume() })
        assertEquals("Walk A", second.state.value!!.title)
        wait { second.stop() }
    }

    @Test fun statusNeverTalksAboutARouteAndExpiresWithSilence() {
        val sec = 1_000_000_000L
        val f = PositionFix(-41.0, 173.0, ClockReading("b", 100 * sec, 1), "gps", false, 5.0)
        val ui = RecordingUi("w", "Walk near Test Hut", SessionState.ACTIVE, null, lastFix = f, fixCount = 2, walkedMetres = 84.0)
        val now = ClockReading("b", 110 * sec, 1)
        assertEquals("Walk near Test Hut" to "Recording · 80 m walked", FollowText.notification(ui, now))
        assertEquals(FollowStatusRules.MAX_FIX_AGE_NANOS - 10 * sec + 1, FollowStatusRules.nanosUntilStale(ui, now))
        val late = now.copy(elapsedNanos = 131 * sec)
        assertEquals("No recent position · 80 m walked", FollowText.notification(ui, late).second)
        assertNull(FollowStatusRules.nanosUntilStale(ui, late))
        assertEquals("Location off · 80 m walked", FollowText.notification(ui.copy(lastGap = GapReason.PROVIDER_DISABLED), now).second)
        assertEquals("Finding your position", FollowText.notification(ui.copy(lastFix = null, fixCount = 0, walkedMetres = 0.0), now).second)
    }

    @Test fun elapsedTimeUsesTheBootClockAndFallsBackToWallTimeAfterARestart() {
        val ui = RecordingUi("w", "Walk", SessionState.ACTIVE, null, started = ClockReading("b", 10_000_000_000, 1_000_000))
        assertEquals(65_000L, FollowText.elapsedMillis(ui, ClockReading("b", 75_000_000_000, 1), wallNow = 0))
        assertEquals(30_000L, FollowText.elapsedMillis(ui, ClockReading("other", 1, 1), wallNow = 1_030_000))
        assertNull(FollowText.elapsedMillis(ui.copy(started = null), null, 0))
    }
}
