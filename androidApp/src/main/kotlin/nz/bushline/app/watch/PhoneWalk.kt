package nz.bushline.app.watch

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.app.tracking.SessionStore
import nz.bushline.app.tracking.TrackingService
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SessionState
import kotlin.math.roundToInt

/** The recording on this phone, as a watch sees and steers it. It is steered as from the notification, by the service. */
class PhoneWalk(
    private val scope: CoroutineScope,
    private val sessions: SessionStore,
    /** Whether the service holds the foreground. Without that, Android lets no walk go on while Bushline is out of sight. */
    private val inForeground: StateFlow<Boolean>,
    private val routes: WalkRoutes,
    /** Tells the service to do one of its actions to the session with this id. */
    private val service: (action: String, session: String) -> Unit,
) : WatchWalk {
    private class Plan(val section: SectionDefinition, val title: String, val id: Int)

    private val steering = Mutex()
    @Volatile private var plan: Plan? = null

    override val changes: Flow<Unit> = flow {
        sessions.settled.join()
        emitAll(combine(sessions.state, inForeground) { ui, _ ->
            planOf(ui)?.let { routes.prepare(it.id, it.section, it.title) }
            Unit
        })
    }

    override fun now(): WalkNow? {
        if (!sessions.settled.isCompleted) return null
        val ui = sessions.state.value?.takeUnless { it.ended } ?: return NO_WALK
        val started = ui.started ?: return NO_WALK
        val state = when {
            ui.state == SessionState.ACTIVE -> WalkNow.RECORDING
            ui.state == SessionState.STOPPED || ui.recovered || !inForeground.value -> WalkNow.STOPPED
            else -> WalkNow.PAUSED
        }
        return WalkNow(state, ui.following, (started.wallTimeMillis / 1000).toInt(), ui.walkedMetres.roundToInt(), planOf(ui)?.id ?: 0)
    }

    /** Over, with all of it saved. */
    private val RecordingUi.ended get() = state == SessionState.STOPPED && problem == null

    /** What it follows, the same object for as long as it is the same. */
    private fun planOf(ui: RecordingUi?): Plan? {
        val section = ui?.section?.takeUnless { ui.ended } ?: return null
        plan?.let { if (it.section === section && it.title == ui.title) return it }
        return Plan(section, ui.title, WalkRoutes.id(section, ui.title)).also { plan = it }
    }

    /** Not in the watch's own scope: what was asked for is done, also if the watch app closes in the meantime. */
    override suspend fun steer(what: Int, started: Int): Boolean = scope.async { steering.withLock { bring(what, started) } }.await()

    private suspend fun bring(what: Int, started: Int): Boolean {
        sessions.settled.join()
        val now = now()
        val ui = sessions.state.value
        if (now == null || ui == null || now.state == WalkNow.NONE || now.started != started) return true
        val action = when (what) {
            PhoneTopic.PAUSE -> TrackingService.ACTION_PAUSE.takeIf { now.state == WalkNow.RECORDING }
            PhoneTopic.CARRY_ON -> TrackingService.ACTION_RESUME.takeIf { now.state != WalkNow.RECORDING }
            else -> TrackingService.ACTION_STOP
        } ?: return true
        if (now.state == WalkNow.STOPPED) return false
        try {
            service(action, ui.sessionId)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Android refused $action", e)
            return false
        }
        withTimeoutOrNull(WAIT_MS) { sessions.state.first { it?.sessionId != ui.sessionId || it.state != ui.state } }
        return true
    }

    override suspend fun route(from: Int, id: Int): WalkRoute {
        sessions.settled.join()
        val ui = sessions.state.value
        val plan = planOf(ui)
        val blob = when {
            from == RouteTopic.PLANNED && plan?.id == id -> routes.planned(id, plan.section, plan.title)
            from == RouteTopic.BACK && id != 0 && now()?.started == id -> routes.back(sessions.runs())
            else -> return WalkRoute.None(WatchMessage.GONE)
        }
        return if (blob == null) WalkRoute.None(WatchMessage.NO_WAY) else WalkRoute.Found(blob)
    }

    private companion object {
        const val TAG = "Watch"
        const val WAIT_MS = 4_000L
        val NO_WALK = WalkNow(WalkNow.NONE, false, 0, 0, 0)
    }
}
