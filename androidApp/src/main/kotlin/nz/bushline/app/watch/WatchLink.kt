package nz.bushline.app.watch

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What became of a message to the watch. [REFUSED]: the user has not allowed Bushline in the Pebble app. */
enum class Sent { TAKEN, FAILED, REFUSED }

/**
 * Answers the Bushline app on one watch (pebble/docs/formats.md, "Messages"). [heard] only notes what the watch wants;
 * one coroutine answers, a message at a time, and it ends with the watch app. What there is to say is for the topics.
 * All calls, and [scope], must be on one thread at a time.
 */
class WatchLink(
    private val scope: CoroutineScope,
    private val tiles: WatchTiles,
    /** Where tiles are read and drawn, so that a message never waits for that to be acknowledged. */
    private val disk: CoroutineDispatcher,
    /** Told when the Pebble app lets messages through, and when it does not. */
    private val allowed: (Boolean) -> Unit,
    /** Milliseconds. */
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val walk: WatchWalk,
    private val library: WatchLibrary,
    private val parts: LineParts,
    private val show: WatchShow,
    private val send: suspend (type: Int, body: ByteArray) -> Sent,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val news = Channel<Unit>(Channel.CONFLATED)
    private var visit: Visit? = null
    private var room = ROOM
    private var failures = 0
    private var refusals = 0
    /** A fault costs an answer. Uncaught it would end the app, and the recording with it. */
    private val faults = CoroutineExceptionHandler { _, fault -> if (fault is Exception) Log.e("Watch", "A question was not answered", fault) else throw fault }

    fun opened() {
        closed()
        begin()
    }

    fun closed() {
        visit?.end()
        visit = null
    }

    /** A message, for this app or the phone script. Any of them opens the link, for this process may be new. */
    fun heard(type: Int, body: ByteArray, most: Int?) {
        allowed(true)
        most?.let { room = it.coerceIn(0, 0xffff) }
        begin().heard(type, body)
    }

    private fun begin(): Visit {
        refusals = 0
        wake(news = true)
        return visit ?: Visit().also { visit = it }
    }

    /** There is something to look at. [news] is worth another try, whatever became of the last ones. */
    private fun wake(news: Boolean) {
        if (news) {
            failures = 0
            this.news.trySend(Unit)
        }
        wake.trySend(Unit)
    }

    /** The watch app from when it opens until it closes. */
    private inner class Visit {
        private val life = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + faults)
        private val map = TileTopic(life, tiles, disk, { room }, clock, log, ::wake)
        private val asked = listOf(PhoneTopic(life, walk, clock, log, ::wake), RouteTopic(life, walk, library, { room }, clock, log, ::wake),
            ListTopic(life, library, { room }, clock, log, ::wake), map)
        private val line = LineTopic(life, library, parts, disk, { asked.any(WatchTopic::busy) }, clock, log, ::wake)
        /** What goes first when there is something to say of several. */
        private val topics = listOf(ShowTopic(life, this@WatchLink, show, ::wake)) + asked + line
        /** What READY last said, or null if it is owed. */
        private var said: Holding? = null

        init { life.launch { while (true) step() } }

        fun heard(type: Int, body: ByteArray) {
            if (type == ASK_HELLO) said = null
            topics.forEach { it.heard(type, body) }
        }

        fun end() {
            life.cancel()
            topics.forEach(WatchTopic::closed)
        }

        private suspend fun step() {
            val ready = holding()
            if (ready == null || failures == TRIES) return wake.receive()
            if (ready != said) return greet(ready)
            val message = topics.firstNotNullOfOrNull(WatchTopic::next) ?: return wake.receive()
            if (give(message.type, message.body)) message.taken()
        }

        /** What READY has to say, or null until this phone has looked at all that it has. */
        private fun holding(): Holding? = Holding(map.edition, topics.fold(0) { all, topic -> all or (topic.answers ?: return null) })

        private suspend fun greet(now: Holding) {
            val from = clock()
            // Before it is sent, so that a HELLO on the way is answered too.
            said = now
            if (give(TELL_READY, ready(now))) {
                log("READY sent at $from ms, taken at ${clock()} ms: edition %08x, answers %x".format(now.edition, now.answers))
                topics.forEach(WatchTopic::greeted)
            } else if (said === now) said = null
        }
    }

    /** Whether the watch took it. If not, waits as long as is right before anything is sent again. */
    private suspend fun give(type: Int, body: ByteArray): Boolean {
        // What was heard before now is no reason to cut the wait short.
        news.tryReceive()
        val wait = when (send(type or APP, body)) {
            Sent.TAKEN -> {
                failures = 0
                refusals = 0
                allowed(true)
                return true
            }
            Sent.FAILED -> RETRY_MS * ++failures
            Sent.REFUSED -> {
                allowed(false)
                REFUSED_MS shl refusals.also { refusals = minOf(it + 1, REFUSED_DOUBLINGS) }
            }
        }
        if (failures < TRIES) withTimeoutOrNull(wait) { news.receive() }
        return false
    }

    companion object {
        const val PROTOCOL = 1
        /** The bit of a type that is to or from this app, and not the phone script. */
        const val APP = 0x40
        const val ASK_HELLO = 1
        const val ASK_TILES = 3
        const val ASK_LIST = 4
        const val ASK_ROUTE = 6
        const val ASK_KEEP = 8
        const val ASK_PHONE = 10
        const val ASK_LINE = 11
        const val TELL_READY = 0x81
        const val TELL_LIST = 0x84
        const val TELL_ROUTE = 0x86
        const val TELL_PHONE = 0x8a
        const val TELL_LINE = 0x8b
        const val TELL_SHOW = 0x8c
        const val TELL_SORRY = 0x8f
        /** The longest body any watch takes, until this one says. */
        private const val ROOM = 1900
        private const val TRIES = 4
        private const val RETRY_MS = 400L
        private const val REFUSED_MS = 2_000L
        /** To some four minutes between tries. */
        private const val REFUSED_DOUBLINGS = 7

        internal fun ready(now: Holding): ByteArray = bytes(9).put(PROTOCOL.toByte()).putInt(now.edition).putInt(now.answers).array()
        internal fun bytes(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        internal fun int(body: ByteArray, at: Int) = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(at)
    }
}
