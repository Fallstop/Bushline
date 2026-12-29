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

/** While one rests, positions keep coming from about the same place: no loss, no distance, nothing to write. */
class WalkAtRestTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher())

    private class Clock(var seconds: Long = 100) : TrackingClock {
        override fun now() = ClockReading("boot-a", seconds * 1_000_000_000, 1_790_000_000_000 + seconds * 1000)
    }
    private val clock = Clock()
    private val dir by lazy { temp.newFolder("recordings") }
    private val journals get() = dir.listFiles { f -> f.extension == "btrack" }!!

    // 0.001° of longitude is about 84 m at 41° S.
    private fun fix(lon: Double, accuracy: Double? = 5.0) = PositionFix(-41.0, lon, clock.now(), "gps", false, accuracy)
    private fun store(lossMillis: Long = 60_000) =
        SessionStore(dir, { clock }, scope, Executors.newSingleThreadExecutor().asCoroutineDispatcher(), JournalBatch(maxRecords = 1), lossMillis)
    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }
    private fun SessionStore.until(p: (RecordingUi) -> Boolean) = wait { state.first { it != null && p(it) }!! }
    private fun records(file: File) = mutableListOf<SessionRecord>().also { RouteSessionRecorder.reopen(file, clock, onRecord = it::add).close() }

    /** 5 s apart and never 3 m from where one rests, as GPS wanders under a good sky. */
    private fun SessionStore.rests(lon: Double, seconds: Int, token: Long) = repeat(seconds / 5) {
        clock.seconds += 5
        val east = listOf(0.7, -1.4, 0.2, 1.5, -0.9)[it % 5]
        val north = listOf(-1.1, 0.3, 1.5, -0.6, 0.0)[it % 5]
        wait { accept(fix(lon + east / 84_000).copy(latitude = -41.0 + north / 111_195), token).join() }
    }

    @Test fun aRestIsNoGapNoDistanceAndNothingToWrite() {
        val s = store()
        s.prepareWalk("Rest")
        val token = wait { s.startPrepared() }!!
        fun walk(lon: Double) { clock.seconds += 5; wait { s.accept(fix(lon), token).join() } }
        walk(173.0)
        walk(173.0001)
        val journal = journals.single()
        val written = journal.length()
        val before = s.state.value!!
        s.rests(173.0001, 100, token)
        val resting = s.state.value!!
        assertEquals(FollowStatus("Recording", true, FollowTone.GOOD), FollowStatusRules.of(resting, clock.now()))
        assertEquals(clock.now(), resting.lastFix!!.time)
        assertTrue("nothing to draw", resting.onlyLater(before))
        assertEquals(written, journal.length())
        walk(173.0002)
        val live = s.state.value!!
        assertFalse(live.onlyLater(resting))
        assertEquals(listOf(3), live.trail.map { it.size })
        assertEquals(16.8, live.walkedMetres, 0.1)
        wait { s.stop() }
        assertEquals(listOf(RecordKind.START, RecordKind.FIX, RecordKind.FIX, RecordKind.FIX, RecordKind.STOP), records(journal).map { it.kind })
        val saved = LibraryStore(temp.newFolder(), dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
            .also { runBlocking { it.rescanWalks().join() } }.walks.value.single()
        assertEquals(live.trail, saved.lines)
        assertEquals(live.walkedMetres, saved.distance, 1e-6)
        assertEquals(115_000L, saved.endedMillis - saved.startedMillis)
    }

    @Test fun positionsThatStopAtRestAreStillALoss() {
        // Found by the timer, or by the time between two positions if the phone slept past that.
        for (lossMillis in listOf(150L, 60_000L)) {
            val s = store(lossMillis)
            s.prepareWalk("Loss")
            val token = wait { s.startPrepared() }!!
            clock.seconds += 5
            wait { s.accept(fix(173.0), token).join() }
            s.rests(173.0, 10, token)
            if (lossMillis < 1000) s.until { it.lastGap == GapReason.LOST_FIX }
            clock.seconds += 40
            assertEquals("No recent position", FollowStatusRules.of(s.state.value!!, clock.now()).label)
            wait { s.accept(fix(173.0), token).join() }
            assertEquals("Recording", FollowStatusRules.of(s.state.value!!, clock.now()).label)
            assertEquals(listOf(1, 1), s.state.value!!.trail.map { it.size })
            wait { s.stop() }
        }
        assertTrue(journals.all { f -> records(f).count { it.gap == GapReason.LOST_FIX } == 1 })
    }

    @Test fun aPoorPositionWhereOneRestsIsNoGapYet() {
        val r = RouteSessionRecorder.start(dir, null, clock)
        val token = r.callbackToken()
        clock.seconds += 5
        r.accept(fix(173.0), token)
        clock.seconds += 5
        assertNull(r.accept(fix(173.00001, accuracy = 90.0), token))
        assertNull(r.accept(fix(173.00001, accuracy = null), token))
        clock.seconds += 5
        val still = r.accept(fix(173.00001), token)!!
        assertNull(still.rejection)
        assertFalse(still.recorded)
        clock.seconds += 5
        assertEquals(FixRejection.POOR_ACCURACY, r.accept(fix(173.0001, accuracy = 90.0), token)!!.rejection)
        r.stop()
        r.close()
        assertEquals(listOf(GapReason.REJECTED_FIX), records(r.file).mapNotNull { it.gap })
    }

    @Test fun aLongRestOnARouteKeepsItsMatch() {
        val line = SectionDefinition("doc:T", "r", "part-1", (0..4).map { TrackVertex(-41.0, 173.0 + it * 0.001) }, 0.0, 330.0)
        val r = RouteSessionRecorder.start(dir, TrackSection(line), clock)
        val token = r.callbackToken()
        assertEquals(ProjectionStatus.MATCHED, r.accept(fix(173.001), token)!!.status)
        repeat(60) {
            clock.seconds += 5
            assertFalse(r.accept(fix(173.00101), token)!!.recorded)
        }
        clock.seconds += 5
        assertEquals(ProjectionStatus.MATCHED, r.accept(fix(173.0011), token)!!.status)
        r.stop()
        r.close()
        assertEquals(listOf(RecordKind.START, RecordKind.FIX, RecordKind.FIX, RecordKind.STOP), records(r.file).map { it.kind })
    }

    @Test fun aLongRestBesideARouteIsMatchedAgainOnTheWayBack() {
        val line = SectionDefinition("doc:T", "r", "part-1", (0..4).map { TrackVertex(-41.0, 173.0 + it * 0.001) }, 0.0, 330.0)
        val r = RouteSessionRecorder.start(dir, TrackSection(line), clock)
        val token = r.callbackToken()
        fun status(lon: Double, lat: Double = -41.0): ProjectionStatus? {
            clock.seconds += 5
            return r.accept(fix(lon).copy(latitude = lat), token)!!.status
        }
        assertEquals(ProjectionStatus.MATCHED, status(173.001))
        assertEquals(ProjectionStatus.OFF_ROUTE, status(173.001, -40.9994))
        repeat(120) { assertNull("still at rest", status(173.00101, -40.9994)) }
        assertEquals(ProjectionStatus.MATCHED, status(173.001))
        r.stop()
        r.close()
        assertTrue(records(r.file).none { it.kind == RecordKind.GAP })
    }
}
