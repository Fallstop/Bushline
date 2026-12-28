package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.watch.WatchLink.Companion.ASK_LINE
import java.io.IOException

/**
 * LINE: brings the walks and routes that only the phone script has into the Library. The watch passes on what the two say
 * to each other and may lose any of it, so whatever is not answered is asked again, a few times. All else goes first.
 */
internal class LineTopic(
    private val visit: CoroutineScope,
    private val library: WatchLibrary,
    private val parts: LineParts,
    private val disk: CoroutineDispatcher,
    /** Whether the watch waits for something else. */
    private val owed: () -> Boolean,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var question: WatchMessage? = null
    /** What the script was last told, and how far that has come. */
    private var said: ByteArray? = null
    private val way = MutableStateFlow(OWED)
    private var heardAt = clock()
    private var later: Job? = null
    private val pieces = Channel<ByteArray>(4 * PIECES, BufferOverflow.DROP_OLDEST)
    /** The last that the script has sent, until it is looked at. */
    private val list = MutableStateFlow<List<Gift>?>(null)
    /** What the script has been told of in this visit. It may not have heard. */
    private val settled = HashSet<Gift>()
    /** How often a thing did not come, or was not what the list said of it. */
    private var doubts = 0

    override val answers get() = if (library.ready.value && library.number != null) 1 shl ASK_LINE else 0
    override val busy get() = false

    init { visit.launch { work() } }

    override fun heard(type: Int, body: ByteArray) {
        if (type and WatchLink.APP.inv() != ASK_LINE) heardAt = clock()
        // What this app says to the script is heard here too, as the watch passes it on.
        if (type == ASK_LINE && body.contentEquals(said)) {
            question = null
            way.value = PASSED
        }
        if (type != ASK_LINE or WatchLink.APP) return
        when (body.firstOrNull()?.toInt()) {
            HAVE -> list.value = gifts(body)
            PIECE -> if (body.size > HEAD) pieces.trySend(body)
        }
    }

    override fun next(): WatchMessage? {
        val message = question ?: return null
        val rest = heardAt + QUIET_MS - clock()
        if (rest <= 0 && !owed()) return message
        if (later?.isActive != true) later = visit.launch { delay(maxOf(rest, QUIET_MS / 4)); wake(false) }
        return null
    }

    private suspend fun work() {
        library.ready.first { it }
        library.count()
        // READY has more to say.
        wake(true)
        val number = library.number ?: return
        withContext(disk) { parts.sweep() }
        var ask = true
        while (true) {
            if (ask) ask(number)
            // One that does not answer is left alone until it speaks by itself.
            val gifts = list.filterNotNull().first()
            list.value = null
            ask = takeAll(gifts)
        }
    }

    /** Asks what this Library lacks until a list comes, or for as long as makes sense. */
    private suspend fun ask(number: Int) {
        var wait = LIST_MS
        repeat(TRIES) {
            say(WatchLink.bytes(5).put(LACK).putInt(number).array())
            if (withTimeoutOrNull(wait) { list.filterNotNull().first() } != null) return
            wait *= 2
        }
        log("LINE: the phone script does not answer")
    }

    /** Whether to ask for another list: this one was full, or is no longer right. A new one ends it. */
    private suspend fun takeAll(gifts: List<Gift>): Boolean {
        val before = settled.size
        val doubted = doubts
        for (gift in gifts) {
            if (list.value != null || doubts >= DOUBTS) return false
            take(gift)
        }
        return gifts.size >= FULL && settled.size > before || doubts > doubted
    }

    private suspend fun take(gift: Gift) {
        // Of a kind that this version does not know.
        if (gift.kind != Gift.WALK && gift.kind != Gift.ROUTE) return
        if (library.has(gift)) return done(gift)
        if (gift.bytes !in 1..MOST_BYTES) {
            log("LINE: $gift is too long")
            return done(gift)
        }
        val began = clock()
        if (!fetch(gift)) return
        val bytes = withContext(disk) { parts.whole(gift) }
        if (bytes == null) {
            log("LINE: $gift did not come as it was sent")
            doubts++
            return
        }
        val taken = library.take(gift, bytes)
        log("LINE: $gift, taken: $taken, ${clock() - began} ms after it was asked for")
        if (taken != Taken.LATER) done(gift)
    }

    /** Asks for what is still missing of [gift]. False if something newer is offered first, or this phone has no room. */
    private suspend fun fetch(gift: Gift): Boolean {
        var here = withContext(disk) { parts.length(gift) }
        var silent = 0
        while (here < gift.bytes) {
            if (list.value != null) return false
            val count = minOf(PIECES, (gift.bytes - here + PIECE_BYTES - 1) / PIECE_BYTES)
            say(WatchLink.bytes(10).put(SEND).putInt(gift.id).putInt(here).put(count.toByte()).array())
            val before = here
            val end = minOf(gift.bytes, here + count * PIECE_BYTES)
            while (here < end) {
                val piece = withTimeoutOrNull(PIECE_MS) { pieces.receive() } ?: break
                if (WatchLink.int(piece, 1) != gift.id) continue
                val from = WatchLink.int(piece, 5)
                here = try {
                    withContext(disk) { parts.add(gift, from, piece, HEAD) }
                } catch (e: IOException) {
                    log("LINE: cannot keep $gift: ${e.message}")
                    doubts = DOUBTS
                    return false
                }
                // The last of them, and one before it was lost.
                if (from > here && from + piece.size - HEAD >= end) break
            }
            silent = if (here > before) 0 else silent + 1
            if (silent == TRIES) {
                doubts++
                return false
            }
        }
        return true
    }

    /** The script need not offer it again. */
    private suspend fun done(gift: Gift) {
        withContext(disk) { parts.drop(gift) }
        say(WatchLink.bytes(5).put(DONE).putInt(gift.id).array())
        settled += gift
    }

    /** Comes back once the watch has passed it on. It does not if it has something else to do just then, so it is told again, a few times. */
    private suspend fun say(body: ByteArray) {
        said = body
        way.value = OWED
        repeat(TRIES) { tries ->
            // It can be passed on, and the next word be due, before this phone hears that the watch took it.
            question = WatchMessage(WatchLink.TELL_LINE, body) { if (question === it) { question = null; way.value = TAKEN } }
            wake(false)
            way.first { it != OWED }
            if (withTimeoutOrNull(PASS_MS shl tries) { way.first { it == PASSED } } != null) return
            way.value = OWED
        }
    }

    private companion object {
        // From this app to the script, and back.
        const val LACK: Byte = 0
        const val SEND: Byte = 1
        const val DONE: Byte = 2
        const val HAVE = 0
        const val PIECE = 1
        // How far a word to the script has come.
        const val OWED = 0
        const val TAKEN = 1
        const val PASSED = 2
        /** What comes before the bytes of a piece. */
        const val HEAD = 9
        const val GIFT = 13
        const val FULL = 15
        const val PIECES = 4
        const val PIECE_BYTES = 200
        /** More than the script can keep of all walks together. */
        const val MOST_BYTES = 1 shl 20
        const val QUIET_MS = 1_000L
        const val TRIES = 3
        /** Then it is left for the next time that the watch app opens. */
        const val DOUBTS = 3
        const val LIST_MS = 10_000L
        const val PIECE_MS = 5_000L
        /** Twice as long after each. */
        const val PASS_MS = 1_200L

        fun gifts(body: ByteArray) = (1..body.size - GIFT step GIFT).map {
            Gift(WatchLink.int(body, it), body[it + 4].toInt(), WatchLink.int(body, it + 5), WatchLink.int(body, it + 9))
        }
    }
}
