package nz.bushline.app.shell

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.shared.geo.LatLon
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class PlanTapsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val state = MutableStateFlow(ShellState().startPlan(PlanDraft()))
    private val session = state.value.plan!!.session
    private fun p(i: Int) = LatLon(-41.0, 173.0 + i * 0.001)
    private fun snapped(i: Int) = LatLon(-41.0001, 173.0 + i * 0.001)

    @After fun stop() = scope.cancel()

    private fun settle(taps: PlanTaps) = runBlocking { withTimeout(5_000) { while (!taps.idle) delay(5) } }

    @Test fun tapsLandInTheOrderTheyWereMadeEvenWhenAnEarlierSnapIsSlower() {
        val taps = PlanTaps(scope, state::update, timeoutMs = 2_000)
        taps.tap(session, p(1)) { Thread.sleep(200); snapped(1) }
        taps.tap(session, p(2)) { snapped(2) }
        taps.tap(session, p(3), null)
        settle(taps)
        assertEquals(listOf(snapped(1), snapped(2), p(3)), state.value.plan!!.points)
    }

    @Test fun aSnapThatTakesTooLongOrFailsLeavesThePointWhereItWasTapped() {
        val taps = PlanTaps(scope, state::update, timeoutMs = 50)
        taps.tap(session, p(1)) { Thread.sleep(1_000); snapped(1) }
        taps.tap(session, p(2)) { error("no network") }
        taps.tap(session, p(3)) { snapped(3) }
        settle(taps)
        assertEquals(listOf(p(1), p(2), snapped(3)), state.value.plan!!.points)
    }

    @Test fun aTapForAPlanThatHasClosedOrBeenReplacedIsDropped() {
        val taps = PlanTaps(scope, state::update)
        taps.tap(session, p(1)) { Thread.sleep(50); snapped(1) }
        state.update { it.copy(plan = null) }
        settle(taps)
        assertEquals(null, state.value.plan)
        state.value = ShellState().startPlan(PlanDraft())
        taps.tap(session, p(2), null)
        settle(taps)
        assertEquals(emptyList<LatLon>(), state.value.plan!!.points)
    }
}
