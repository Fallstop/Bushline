package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.watch.WatchLink.Companion.ASK_ROUTE

/** ROUTE: a line to follow that this phone has. Only the last one asked for is answered. */
internal class RouteTopic(
    private val visit: CoroutineScope,
    private val walk: WatchWalk,
    private val library: WatchLibrary,
    private val room: () -> Int,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var making: Job? = null
    private var answer: WatchMessage? = null

    override val answers get() = walk.now()?.let {
        (1 shl BITS + PLANNED) or (if (it.underWay) 1 shl BITS + BACK else 0) or if (library.ready.value) (1 shl BITS + SAVED) or (1 shl BITS + WALKED) else 0
    }
    override val busy get() = making?.isActive == true

    override fun heard(type: Int, body: ByteArray) {
        if (type != ASK_ROUTE or WatchLink.APP || body.size < HEAD) return
        making?.cancel()
        answer = null
        val from = body[0].toInt()
        val id = WatchLink.int(body, 1)
        val began = clock()
        making = visit.launch {
            val route = withTimeoutOrNull(PATIENCE_MS) {
                if (from != SAVED && from != WALKED) return@withTimeoutOrNull walk.route(from, id)
                library.ready.first { it }
                library.route(from, id)
            }
            answer = when (route) {
                // It is ready the next time.
                null -> sorry(WatchMessage.ON_PHONE)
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
        /** A saved route of the Library. */
        const val SAVED = 1
        const val BACK = 3
        /** A recorded walk of the Library. */
        const val WALKED = 4
        const val PLANNED = 5
        private const val PATIENCE_MS = 5_500L
        /** Each kind of route has a bit of its own in READY, from this one on. */
        private const val BITS = 24
        /** Which it is and its id, in the question and before the answer. */
        private const val HEAD = 5
    }
}
