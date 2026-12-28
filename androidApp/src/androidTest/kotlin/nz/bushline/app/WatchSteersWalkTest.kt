package nz.bushline.app

import android.Manifest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.TrackingService
import nz.bushline.app.watch.PhoneTopic
import nz.bushline.app.watch.WalkNow
import nz.bushline.shared.tracking.SessionState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A watch pauses a walk, carries on and ends it while this phone is asleep. Android lets an app under test do more out
 * of sight than others, so this shows what the service does, and not that Android allows it.
 */
@RunWith(AndroidJUnit4::class)
class WatchSteersWalkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as BushlineApplication
    private val graph get() = app.graph
    private val awake get() = app.getSystemService(PowerManager::class.java).isInteractive

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()

    private fun waitFor(what: String, p: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        while (!p()) {
            assertTrue("Timed out: $what. Session ${graph.sessions.state.value}", SystemClock.elapsedRealtime() < end)
            SystemClock.sleep(50)
        }
    }

    @Before fun grant() {
        listOfNotNull(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null)
            .forEach { instrumentation.uiAutomation.grantRuntimePermission(app.packageName, it) }
        instrumentation.runOnMainSync { graph.location.refreshAccess() }
        // A run that was cut short leaves its walk to be recovered.
        runBlocking { graph.sessions.settled.join(); graph.sessions.stop(); graph.sessions.dismiss().join() }
    }

    @After fun wake() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        waitFor("awake") { awake }
        onMain { TrackingService.send(app, TrackingService.ACTION_STOP) }
        waitFor("ended") { !TrackingService.inForeground.value && graph.sessions.state.value?.state.let { it == null || it == SessionState.STOPPED } }
        runBlocking { graph.sessions.dismiss().join() }
    }

    @Test fun aWalkIsPausedResumedAndEndedWhileThePhoneSleeps() = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        lateinit var screen: ShellViewModel
        scenario.onActivity {
            screen = ViewModelProvider(it)[ShellViewModel::class.java]
            graph.sessions.prepareWalk("Walk, from the wrist")
            TrackingService.startForeground(it, TrackingService.ACTION_START)
        }
        val recording = { LocationDemand.RECORDING in graph.location.live.value.demands }
        waitFor("recording") { graph.watchWalk.now()?.state == WalkNow.RECORDING && recording() }
        instrumentation.runOnMainSync { screen.update { it.copy(confirm = Confirm.EndRecording) } }
        shell("input keyevent KEYCODE_SLEEP")
        waitFor("asleep") { !awake }

        val began = graph.watchWalk.now()!!.started
        val steer = { what: Int -> runBlocking { graph.watchWalk.steer(what, began) } }
        assertTrue(steer(PhoneTopic.PAUSE))
        assertEquals(WalkNow.PAUSED, graph.watchWalk.now()!!.state)
        waitFor("location released") { !recording() }
        assertTrue("the service holds the foreground", TrackingService.inForeground.value)

        assertTrue(steer(PhoneTopic.CARRY_ON))
        assertEquals(WalkNow.RECORDING, graph.watchWalk.now()!!.state)
        waitFor("location asked for again") { recording() }
        waitFor("the map keeps with the walker, as after Resume") { screen.state.value.keepCentred }

        assertTrue("another walk is not touched", runBlocking { graph.watchWalk.steer(PhoneTopic.END, began - 1) })
        assertEquals(WalkNow.RECORDING, graph.watchWalk.now()!!.state)
        assertTrue(steer(PhoneTopic.END))
        assertEquals(WalkNow.NONE, graph.watchWalk.now()!!.state)
        waitFor("the service gone") { !TrackingService.inForeground.value && !recording() }
        assertFalse(screen.state.value.keepCentred)
        assertNull("nothing left to ask", screen.state.value.confirm)
    }

    private val recording get() = graph.sessions.state.value?.state == SessionState.ACTIVE && LocationDemand.RECORDING in graph.location.live.value.demands

    private fun onMain(what: () -> Unit) = instrumentation.runOnMainSync(what)

    private fun start(title: String) {
        graph.sessions.prepareWalk(title)
        TrackingService.startForeground(app, TrackingService.ACTION_START)
    }

    @Test fun whatIsMeantForAWalkThatHasEndedDoesNothingToTheNext() = ActivityScenario.launch(MainActivity::class.java).use {
        onMain { start("The first") }
        waitFor("recording") { recording }
        val first = graph.sessions.state.value!!.sessionId
        onMain { TrackingService.send(app, TrackingService.ACTION_STOP) }
        waitFor("ended") { !recording && !TrackingService.inForeground.value }

        onMain { TrackingService.send(app, TrackingService.ACTION_RESUME, first) }
        repeat(40) { SystemClock.sleep(10); assertFalse("it is over", TrackingService.inForeground.value) }

        onMain { start("The second"); TrackingService.send(app, TrackingService.ACTION_STOP, first) }
        waitFor("the second") { graph.sessions.state.value?.sessionId != first }
        SystemClock.sleep(1_000)
        assertTrue("the second goes on: ${graph.sessions.state.value}", recording)
    }

    @Test fun aWalkGoesOnThatIsPausedAndCarriedOnWhileTheScreenIsBusy() = ActivityScenario.launch(MainActivity::class.java).use {
        onMain { start("Walk, two buttons") }
        waitFor("recording") { recording }
        val main = Handler(Looper.getMainLooper())
        val busy = AtomicBoolean(true)
        fun drawMuch() { SystemClock.sleep(30); if (busy.get()) main.post(::drawMuch) }
        main.post(::drawMuch)
        try {
            repeat(10) {
                onMain { TrackingService.send(app, TrackingService.ACTION_PAUSE); TrackingService.send(app, TrackingService.ACTION_RESUME) }
                SystemClock.sleep(400)
                waitFor("recording again, time $it") { recording && TrackingService.inForeground.value }
            }
        } finally { busy.set(false) }
    }
}
