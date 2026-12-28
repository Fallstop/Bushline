package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What became of a message to the watch. [REFUSED]: the user has not allowed Bushline in the Pebble app. */
enum class Sent { TAKEN, FAILED, REFUSED }

/**
 * Answers the Bushline app on one watch (pebble/docs/formats.md, "Messages"). [heard] only notes what the watch wants;
 * one coroutine answers, a message at a time, and it ends with the watch app. All calls, and [scope], must be on one
 * thread at a time.
 */
class WatchLink(
    private val scope: CoroutineScope,
    private val tiles: WatchTiles,
    /** Where tiles are read, so that a message never waits for the disk to be acknowledged. */
    private val disk: CoroutineDispatcher,
    /** Told when the Pebble app lets messages through, and when it does not. */
    private val allowed: (Boolean) -> Unit,
    /** Milliseconds, for [log] only. */
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val send: suspend (type: Int, body: ByteArray) -> Sent,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var answering: Job? = null
    private var holding: Holding? = null
    /** What READY last said, or null if it is owed. */
    private var said: Holding? = null
    private var room = ROOM
    private var failures = 0
    private var refusals = 0
    private var asked: WatchQuestion? = null
    private var keep: WatchQuestion? = null

    fun opened() {
        closed()
        begin()
    }

    fun closed() {
        answering?.cancel()
        answering = null
        holding = null
        said = null
        asked = replace(asked, null)
        keep = replace(keep, null)
    }

    /** A message, for this app or the phone script. Any of them opens the link, for this process may be new. */
    fun heard(type: Int, body: ByteArray, most: Int?) {
        allowed(true)
        most?.let { room = it.coerceIn(0, 0xffff) }
        when (type) {
            ASK_HELLO -> said = null
            ASK_TILES or APP -> asked = replace(asked, WatchQuestion(ASK_TILES, body, clock()))
            ASK_KEEP or APP -> keep = replace(keep, WatchQuestion(ASK_KEEP, body, clock()))
        }
        begin()
    }

    private fun begin() {
        failures = 0
        refusals = 0
        wake.trySend(Unit)
        if (answering?.isActive == true) return
        answering = scope.launch {
            launch { tiles.holding.collect { holding = it; wake.trySend(Unit) } }
            while (true) step()
        }
    }

    private suspend fun step() {
        val now = holding
        val question = asked ?: keep
        when {
            now == null || failures == TRIES -> wake.receive()
            now != said -> ready(now)
            question != null -> answer(question)
            else -> wake.receive()
        }
    }

    private suspend fun ready(now: Holding) {
        val from = clock()
        // Before it is sent, so that a HELLO on the way is answered too.
        said = now
        val body = bytes(9).put(PROTOCOL.toByte()).putInt(now.edition).putInt(now.answers).array()
        if (give(TELL_READY, body)) log("READY sent at $from ms, taken at ${clock()} ms: edition %08x, answers %x".format(now.edition, now.answers))
        else if (said === now) said = null
    }

    private suspend fun answer(question: WatchQuestion) {
        val message = question.message ?: withContext(disk) { question.next(tiles, room) }
        question.message = message
        if (question.dropped) return
        if (message != null) {
            if (!give(message.type, message.body)) return
            question.taken(message)
            if (message.type != TELL_SORRY) return
        }
        if (question.dropped) return
        log("$question, all in ${clock() - question.at} ms")
        if (asked === question) asked = null else keep = null
    }

    /** Whether the watch took it. If not, waits as long as is right before anything is sent again. */
    private suspend fun give(type: Int, body: ByteArray): Boolean {
        // What was heard before now is no reason to cut the wait short.
        wake.tryReceive()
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
        if (failures < TRIES) withTimeoutOrNull(wait) { wake.receive() }
        return false
    }

    private fun replace(old: WatchQuestion?, new: WatchQuestion?): WatchQuestion? {
        if (old != null) {
            old.dropped = true
            log("$old, dropped after ${clock() - old.at} ms")
        }
        return new
    }

    companion object {
        const val PROTOCOL = 1
        /** The bit of a type that is to or from this app, and not the phone script. */
        const val APP = 0x40
        const val ASK_HELLO = 1
        const val ASK_TILES = 3
        const val ASK_KEEP = 8
        const val TELL_READY = 0x81
        const val TELL_SORRY = 0x8f
        /** The longest body any watch takes, until this one says. */
        private const val ROOM = 1900
        private const val TRIES = 4
        private const val RETRY_MS = 400L
        private const val REFUSED_MS = 2_000L
        /** To some four minutes between tries. */
        private const val REFUSED_DOUBLINGS = 7

        internal fun bytes(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    }
}
