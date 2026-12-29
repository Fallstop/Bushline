package nz.bushline.app.tracking

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nz.bushline.app.BushlineApplication
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.SessionState

/**
 * Foreground service of type location that keeps a recording alive while the screen is off. It
 * starts only from a visible user action, posts its notification immediately, never restarts
 * itself (no START_STICKY: a recovered session waits, paused, for the user) and holds no wake lock.
 * While paused it stays in the foreground without location so Resume from the notification works.
 */
class TrackingService : Service() {
    private lateinit var scope: CoroutineScope
    private var attached = false
    /** Starts still waiting for the store; a double tap sends two, and only one finds the prepared walk. */
    private var starting = 0
    private var staleRefresh: Job? = null
    private val graph get() = (application as BushlineApplication).graph
    private lateinit var notifications: RecordingNotification
    /** The distance waits while the screen is off: [NotificationWords]. */
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { presentAgain() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scope = MainScope()
        notifications = RecordingNotification(this)
        ContextCompat.registerReceiver(this, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            graph.sessions.state.collect { ui ->
                if (attached && ui?.state == SessionState.STOPPED) finish()
                else if (attachedOrPaused(ui)) present(ui!!)
            }
        }
        scope.launch {
            graph.location.live.collect { live ->
                if (!attached) return@collect
                when (live.source) {
                    LocationSourceState.PROVIDER_DISABLED -> graph.sessions.markGap(GapReason.PROVIDER_DISABLED)
                    LocationSourceState.PERMISSION_REQUIRED -> graph.sessions.markGap(GapReason.PERMISSION_LOST)
                    else -> Unit
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val walk = intent?.getStringExtra(EXTRA_WALK)
        // The ended walk stays in the state until the next has begun, and must not end that one.
        val held = graph.sessions.state.value?.takeIf { foreground.value && it.state in UNDER_WAY }?.sessionId
        if (walk != null && walk != held) {
            if (!foreground.value) stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START, ACTION_RESUME -> {
                // A paused walk holds the foreground. Asked for it again from the background, Android may refuse.
                if (!foreground.value && !enterForeground()) return START_NOT_STICKY
                starting++
                scope.launch {
                    val token = if (intent.action == ACTION_START) graph.sessions.startPrepared() else graph.sessions.resume()
                    starting--
                    // A start that found nothing must not take location away from one that did, or is about to.
                    if (token != null) attach(token) else if (!attached && starting == 0) finish()
                }
            }
            ACTION_PAUSE -> scope.launch {
                // Pause is written before the source stops, so later fixes can't enter the journal.
                graph.sessions.pause()
                detach()
                // While this waited for a busy screen, the walk may have been carried on.
                if (graph.sessions.state.value?.state !in UNDER_WAY) finish()
            }
            ACTION_STOP -> scope.launch {
                graph.sessions.stop()
                detach()
                finish()
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean = try {
        ServiceCompat.startForeground(this, RecordingNotification.ID, notifications.starting(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        foreground.value = true
        true
    } catch (e: Exception) {
        // Missing location permission or a background start the platform refused.
        stopSelf()
        false
    }

    private fun attach(token: Long) {
        graph.location.setRecordingSink { fix -> graph.sessions.accept(fix, token) }
        graph.location.setDemand(LocationDemand.RECORDING, true)
        attached = true
        graph.sessions.state.value?.let(::present)
    }

    /**
     * Posts the shared status and re-evaluates fresh position classifications when the fix turns
     * 30 s old, so silence alone expires both matched and non-matched states. One pending
     * delay at most; no wake lock, so a sleeping CPU may refresh it late but never early.
     */
    private fun present(ui: RecordingUi) {
        val now = graph.location.now()
        notifications.update(ui, now)
        staleRefresh?.cancel()
        val wait = FollowStatusRules.nanosUntilStale(ui, now) ?: return
        staleRefresh = scope.launch {
            delay(wait / 1_000_000 + 1)
            presentAgain()
        }
    }

    private fun presentAgain() { graph.sessions.state.value?.takeIf(::attachedOrPaused)?.let(::present) }

    private fun detach() {
        if (!attached) return
        attached = false
        graph.location.setRecordingSink(null)
        graph.location.setDemand(LocationDemand.RECORDING, false)
    }

    private fun finish() {
        staleRefresh?.cancel()
        detach()
        foreground.value = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun attachedOrPaused(ui: RecordingUi?) = ui != null && (attached || ui.state == SessionState.PAUSED) && ui.state != SessionState.STOPPED

    override fun onDestroy() {
        foreground.value = false
        // Destroyed without the user stopping (system or test teardown): keep the journal honest.
        if (attached) graph.sessions.let { s -> graph.appScope.launch { s.pause() } }
        detach()
        NotificationManagerCompat.from(this).cancel(RecordingNotification.ID)
        unregisterReceiver(screenOn)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "nz.bushline.app.tracking.START"
        const val ACTION_RESUME = "nz.bushline.app.tracking.RESUME"
        const val ACTION_PAUSE = "nz.bushline.app.tracking.PAUSE"
        const val ACTION_STOP = "nz.bushline.app.tracking.STOP"
        /** The session an action is meant for. It does nothing to another, nor to one that the service does not hold in the foreground. */
        private const val EXTRA_WALK = "nz.bushline.app.tracking.WALK"
        private val UNDER_WAY = setOf(SessionState.ACTIVE, SessionState.PAUSED)

        private val foreground = MutableStateFlow(false)
        /** Whether the service runs in the foreground. While it does, a paused walk can be carried on from anywhere. */
        val inForeground: StateFlow<Boolean> = foreground.asStateFlow()

        fun intent(context: Context, action: String, walk: String? = null): Intent =
            Intent(context, TrackingService::class.java).setAction(action).putExtra(EXTRA_WALK, walk)

        /** Only from a visible UI action: the platform refuses location services started from the background. */
        fun startForeground(context: Context, action: String) = ContextCompat.startForegroundService(context, intent(context, action))

        fun send(context: Context, action: String, walk: String? = null) { context.startService(intent(context, action, walk)) }
    }
}
