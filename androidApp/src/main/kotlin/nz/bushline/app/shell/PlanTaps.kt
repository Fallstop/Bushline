package nz.bushline.app.shell

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.shared.geo.LatLon
import java.util.concurrent.atomic.AtomicInteger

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
    private class Tap(val session: Long, val at: LatLon, val snap: (() -> LatLon)?)

    private val taps = Channel<Tap>(Channel.UNLIMITED)
    private val waiting = AtomicInteger()

    init {
        scope.launch {
            for (t in taps) {
                val placed = t.snap?.let { snap ->
                    // Caught here: a failed child would cancel the scope, and with it every later tap.
                    val found = scope.async(io) { runCatching(snap).getOrNull() }
                    withTimeoutOrNull(timeoutMs) { found.await() } ?: t.at.also { found.cancel() }
                } ?: t.at
                update { s -> add(s, t.session, placed) }
                waiting.decrementAndGet()
            }
        }
    }

    /** No tap is waiting, so a point that needs no snap can be added straight away. */
    val idle: Boolean get() = waiting.get() == 0

    /** Adds [at] to plan [session] once [snap], if any, has moved it, and after every tap before it. */
    fun tap(session: Long, at: LatLon, snap: (() -> LatLon)?) {
        waiting.incrementAndGet()
        taps.trySend(Tap(session, at, snap))
    }

    companion object {
        /** The plan with [p] added, if it is still plan [session] and still being drawn. */
        fun add(s: ShellState, session: Long, p: LatLon): ShellState {
            val plan = s.plan?.takeIf { it.session == session && s.planning } ?: return s
            return s.copy(plan = plan.copy(points = plan.points + p), confirm = null)
        }
    }
}
