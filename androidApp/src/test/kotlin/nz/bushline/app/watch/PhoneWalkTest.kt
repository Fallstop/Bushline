package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionStore
import nz.bushline.app.tracking.TrackingService
import nz.bushline.app.tracking.breakJournal
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors

/** The real store with a service that does as TrackingService does to it. */
class PhoneWalkTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher())
    private var seconds = 100L
    private val clock = object : TrackingClock { override fun now() = ClockReading("boot", seconds * 1_000_000_000, 1_766_900_000_999 + (seconds - 100) * 1000) }
    private val section = SectionDefinition("doc:T1", "r1", "part-1", (0..8).map { TrackVertex(-41.0, 173.0 + it * 0.001) }, 0.0, 600.0)
    private val started = 1_766_900_000

    private inner class Phone {
        val sessions = SessionStore(temp.root, { clock }, scope, Executors.newSingleThreadExecutor().asCoroutineDispatcher(), JournalBatch(maxRecords = 1))
        val inForeground = MutableStateFlow(false)
        val actions = mutableListOf<String>()
        var refuses = false
        val walk = PhoneWalk(scope, sessions, inForeground, WalkRoutes(scope, WatchStays({ null }, { null }, { null }), { _, _ -> null }, { 0 })) { action, session ->
            actions += action.substringAfterLast('.')
            if (refuses) throw IllegalStateException("Not allowed to start service")
            if (session == sessions.state.value?.sessionId) scope.launch {
                when (action) {
                    TrackingService.ACTION_PAUSE -> sessions.pause()
                    TrackingService.ACTION_RESUME -> sessions.resume()
                    TrackingService.ACTION_STOP -> { sessions.stop(); inForeground.value = false }
                }
            }
        }
        private var token = 0L

        fun starts(section: SectionDefinition? = this@PhoneWalkTest.section) = apply {
            if (section == null) sessions.prepareWalk("Walk") else sessions.prepare(section, "Ridge Track")
            inForeground.value = true
            token = wait { sessions.startPrepared() }!!
        }
        fun walks(vararg lon: Double) = lon.forEach {
            seconds += 20
            wait { sessions.accept(PositionFix(-41.0, it, clock.now(), "gps", false, 5.0), token).join() }
        }
        fun recovered() = apply { wait { sessions.recover().join() } }
        fun steer(what: Int, id: Int = started) = wait { walk.steer(what, id) }
        val state get() = walk.now()!!.state
    }

    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }

    @Test fun nothingIsSaidUntilItHasLookedForAWalkItWasStoppedIn() {
        val phone = Phone()
        assertNull(phone.walk.now())
        phone.recovered()
        assertEquals(WalkNow(WalkNow.NONE, false, 0, 0, 0), phone.walk.now())
        wait { phone.walk.changes.first() }
    }

    @Test fun saysTheWalkAndTheRouteThatItFollows() {
        val phone = Phone().recovered().starts()
        phone.walks(173.0, 173.001, 173.002)
        val now = phone.walk.now()!!
        assertEquals(WalkNow(WalkNow.RECORDING, true, started, 168, WalkRoutes.id(section, "Ridge Track")), now)
        val route = Blob((wait { phone.walk.route(5, now.route) } as WalkRoute.Found).blob)
        assertEquals("Ridge Track", route.name)
        assertEquals(600, route.metres)
        assertEquals(listOf("600 15 Finish"), route.passes)
        for ((from, id) in listOf(5 to now.route + 1, 5 to 0, 3 to started + 1, 3 to 0, 0 to started, 4 to started)) {
            assertEquals("$from, $id", WatchMessage.GONE, (wait { phone.walk.route(from, id) } as WalkRoute.None).why)
        }
        phone.steer(PhoneTopic.END)
        assertEquals(WalkNow(WalkNow.NONE, false, 0, 0, 0), phone.walk.now())
        assertEquals(WatchMessage.GONE, (wait { phone.walk.route(5, now.route) } as WalkRoute.None).why)
    }

    @Test fun theWayBackIsTheLineWalkedSoFar() {
        val phone = Phone().recovered().starts(null)
        assertEquals("nowhere yet", WatchMessage.NO_WAY, (wait { phone.walk.route(3, started) } as WalkRoute.None).why)
        phone.walks(173.0, 173.001, 173.002)
        assertEquals(WalkNow(WalkNow.RECORDING, false, started, 168, 0), phone.walk.now())
        val back = Blob((wait { phone.walk.route(3, started) } as WalkRoute.Found).blob)
        assertEquals("Way back", back.name)
        assertEquals(168.0, back.metres.toDouble(), 1.0)
        assertTrue(back.points.first().easting > back.points.last().easting)
    }

    @Test fun pausesCarriesOnAndEndsAndOnceIsAsGoodAsTwice() {
        val phone = Phone().recovered().starts()
        for ((what, state) in listOf(PhoneTopic.CARRY_ON to 1, PhoneTopic.PAUSE to 2, PhoneTopic.PAUSE to 2, PhoneTopic.CARRY_ON to 1, PhoneTopic.CARRY_ON to 1,
            PhoneTopic.PAUSE to 2, PhoneTopic.END to 0, PhoneTopic.END to 0, PhoneTopic.CARRY_ON to 0, PhoneTopic.PAUSE to 0)) {
            assertTrue(phone.steer(what))
            assertEquals("$what", state, phone.state)
        }
        assertEquals(listOf("PAUSE", "RESUME", "PAUSE", "STOP"), phone.actions)
    }

    @Test fun aCommandForAnotherWalkChangesNothing() {
        val phone = Phone().recovered().starts()
        for (id in listOf(started - 1, started + 1, 0, -1)) for (what in 1..3) assertTrue(phone.steer(what, id))
        assertEquals(WalkNow.RECORDING, phone.state)
        assertEquals(emptyList<String>(), phone.actions)
    }

    @Test fun aWalkThatStoppedByItselfIsOnlyForThePhonesOwnScreen() {
        val first = Phone().recovered().starts()
        first.walks(173.0, 173.001)
        wait { first.sessions.closeForTest() }

        val phone = Phone()
        assertNull(phone.walk.now())
        phone.recovered()
        assertEquals(WalkNow(WalkNow.STOPPED, true, started, 84, WalkRoutes.id(section, "Ridge Track")), phone.walk.now())
        assertFalse(phone.steer(PhoneTopic.CARRY_ON))
        assertFalse(phone.steer(PhoneTopic.END))
        assertTrue("it is not recording", phone.steer(PhoneTopic.PAUSE))
        assertEquals(emptyList<String>(), phone.actions)
        assertEquals(SessionState.PAUSED, phone.sessions.state.value!!.state)
        // Carried on from its own screen, it can be steered again.
        phone.inForeground.value = true
        wait { phone.sessions.resume() }
        assertEquals(WalkNow.RECORDING, phone.state)
        assertTrue(phone.steer(PhoneTopic.PAUSE))
        assertEquals(WalkNow.PAUSED, phone.state)
    }

    @Test fun aPausedWalkWhoseServiceIsGoneStoppedByItself() {
        val phone = Phone().recovered().starts()
        phone.steer(PhoneTopic.PAUSE)
        phone.actions.clear()
        phone.inForeground.value = false
        assertEquals(WalkNow.STOPPED, phone.state)
        assertFalse(phone.steer(PhoneTopic.CARRY_ON))
        assertEquals(emptyList<String>(), phone.actions)
    }

    @Test fun aWalkThatThePhoneCannotSaveStoppedByItself() {
        val phone = Phone().recovered().starts()
        phone.walks(173.0, 173.001)
        phone.sessions.breakJournal()
        phone.steer(PhoneTopic.PAUSE)
        assertNotNull(phone.sessions.state.value!!.problem)
        val stopped = WalkNow(WalkNow.STOPPED, true, started, 84, WalkRoutes.id(section, "Ridge Track"))
        assertEquals(stopped, phone.walk.now())
        assertFalse(phone.steer(PhoneTopic.CARRY_ON))
        assertEquals("the way there and back is still wanted", stopped, phone.walk.now())
        for ((from, id) in listOf(5 to stopped.route, 3 to started)) assertTrue(wait { phone.walk.route(from, id) } is WalkRoute.Found)
        // Until it has been read on the phone.
        wait { phone.sessions.dismiss().join() }
        assertEquals(WalkNow.NONE, phone.state)
    }

    @Test fun aWalkThatCouldNotBeStartedIsNone() {
        val phone = Phone().recovered()
        temp.root.deleteRecursively()
        temp.root.writeText("no folder")
        phone.sessions.prepareWalk("Walk")
        assertNull(wait { phone.sessions.startPrepared() })
        assertNotNull(phone.sessions.state.value!!.problem)
        assertEquals(WalkNow(WalkNow.NONE, false, 0, 0, 0), phone.walk.now())
    }

    @Test fun whatAndroidRefusesIsOnlyForThePhone() {
        val phone = Phone().recovered().starts()
        phone.refuses = true
        assertFalse(phone.steer(PhoneTopic.PAUSE))
        assertEquals(WalkNow.RECORDING, phone.state)
    }

    @Test fun aCommandGoesOnWhenTheWatchThatGaveItHasGone() {
        val phone = Phone().recovered().starts()
        val watch = CoroutineScope(SupervisorJob())
        val asked = watch.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { phone.walk.steer(PhoneTopic.END, started) }
        asked.cancel()
        wait { phone.sessions.state.map { it?.state }.first { it == SessionState.STOPPED } }
    }
}
