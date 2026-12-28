package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nz.bushline.app.watch.WatchLink.Companion.ASK_ROUTE

/** ROUTE: a line to follow that this phone has. Only the last one asked for is answered. */
internal class RouteTopic(
    private val visit: CoroutineScope,
    private val walk: WatchWalk,
    private val room: () -> Int,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var making: Job? = null
    private var answer: WatchMessage? = null

    override val answers get() = walk.now()?.let { (1 shl BITS + PLANNED) or if (it.underWay) 1 shl BITS + BACK else 0 }

    override fun heard(type: Int, body: ByteArray) {
        if (type != ASK_ROUTE or WatchLink.APP || body.size < HEAD) return
        making?.cancel()
        answer = null
        val from = body[0].toInt()
        val began = clock()
        making = visit.launch {
            answer = when (val route = walk.route(from, WatchLink.int(body, 1))) {
                is WalkRoute.None -> sorry(route.why)
                is WalkRoute.Found -> if (HEAD + route.blob.size > room()) sorry(WatchMessage.NO_WAY)
                    else WatchMessage(WatchLink.TELL_ROUTE, body.copyOf(HEAD) + route.blob, ::given)
            }.also { log("ROUTE $from: ${it.body.size} bytes, made in ${clock() - began} ms") }
            wake(false)
        }
    }

    override fun next() = answer

    private fun sorry(why: Int) = WatchMessage.sorry(ASK_ROUTE, why, ::given)
    private fun given(it: WatchMessage) { if (answer === it) answer = null }

    companion object {
        const val BACK = 3
        const val PLANNED = 5
        /** Each kind of route has a bit of its own in READY, from this one on. */
        private const val BITS = 24
        /** Which it is and its id, in the question and before the answer. */
        private const val HEAD = 5
    }
}
