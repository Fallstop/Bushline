package nz.bushline.app.shell

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.shared.geo.LatLon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update as changeCount

/**
 * Points tapped while planning, added in the order they were tapped. Snapping onto the walking network
 * reads the disk and sometimes the server, so it runs off the main thread; one that takes longer than
 * [timeoutMs] leaves the point where it was tapped. The network takes one question at a time, so a leg
 * being routed can hold a snap up; the abandoned snap finishes in the background and is ignored.
 */
class PlanTaps(
    private val scope: CoroutineScope,
    private val update: ((ShellState) -> ShellState) -> Unit,
    private val timeoutMs: Long = 700,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Tap(val session: Long, val at: LatLon, val label: String?, val edit: PointEdit?, val snap: (() -> LatLon)?)

    private val taps = Channel<Tap>(Channel.UNLIMITED)
    private val waiting = MutableStateFlow(0)
    val pending = waiting.asStateFlow()

    init {
        scope.launch {
            for (t in taps) {
                val placed = t.snap?.let { snap ->
                    // Caught here: a failed child would cancel the scope, and with it every later tap.
                    val found = scope.async(io) { runCatching(snap).getOrNull() }
                    withTimeoutOrNull(timeoutMs) { found.await() } ?: t.at.also { found.cancel() }
                } ?: t.at
                update { s ->
                    val plan = s.plan
                    if (plan?.session != t.session || !s.planning || (t.edit != null && plan.editing != t.edit)) s
                    else s.copy(plan = plan.put(placed, t.label))
                }
                waiting.changeCount { it - 1 }
            }
        }
    }

    /** No tap is waiting, so a point that needs no snap can be added straight away. */
    val idle: Boolean get() = waiting.value == 0

    /** Adds [at] to plan [session] once [snap], if any, has moved it, and after every tap before it. */
    fun tap(session: Long, at: LatLon, snap: (() -> LatLon)?) {
        enqueue(session, at, null, null, snap)
    }

    fun enqueue(session: Long, at: LatLon, label: String?, edit: PointEdit?, snap: (() -> LatLon)?) {
        waiting.changeCount { it + 1 }
        taps.trySend(Tap(session, at, label, edit, snap))
    }
}
