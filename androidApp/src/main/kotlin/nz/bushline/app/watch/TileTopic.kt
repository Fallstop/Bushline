package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** TILES and KEEP. Those to look at go before those to keep, and a newer question takes the place of the last of its type. */
internal class TileTopic(
    private val visit: CoroutineScope,
    private val tiles: WatchTiles,
    /** Where tiles are read and drawn, so that a message never waits for that to be acknowledged. */
    private val disk: CoroutineDispatcher,
    private val room: () -> Int,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var holding: Holding? = null
    private var asked: WatchQuestion? = null
    private var keep: WatchQuestion? = null
    /** Whose next message is being made. */
    private var making: WatchQuestion? = null

    override val answers get() = holding?.answers
    override val busy get() = asked != null || keep != null
    val edition get() = holding?.edition ?: 0

    init { visit.launch { tiles.holding.collect { holding = it; wake(true) } } }

    override fun heard(type: Int, body: ByteArray) {
        when (type) {
            WatchLink.ASK_TILES or WatchLink.APP -> asked = replace(asked, WatchQuestion(WatchLink.ASK_TILES, body, clock()))
            WatchLink.ASK_KEEP or WatchLink.APP -> keep = replace(keep, WatchQuestion(WatchLink.ASK_KEEP, body, clock()))
        }
    }

    override fun closed() {
        asked = replace(asked, null)
        keep = replace(keep, null)
    }

    override fun next(): WatchMessage? {
        val question = asked ?: keep ?: return null
        val message = question.message
        if (message != null) return WatchMessage(message.type, message.body) {
            question.taken(message)
            if (message.type == WatchLink.TELL_SORRY) finish(question)
        }
        if (making !== question) {
            making = question
            visit.launch { make(question) }
        }
        return null
    }

    private suspend fun make(question: WatchQuestion) {
        val message = withContext(disk) { question.next(tiles, room(), clock) }
        if (making === question) making = null
        question.message = message
        if (message == null) finish(question)
        wake(false)
    }

    private fun finish(question: WatchQuestion) {
        if (question.dropped) return
        log("$question, all in ${clock() - question.at} ms")
        if (asked === question) asked = null else keep = null
    }

    private fun replace(old: WatchQuestion?, new: WatchQuestion?): WatchQuestion? {
        if (old != null) {
            old.dropped = true
            log("$old, dropped after ${clock() - old.at} ms")
        }
        return new
    }
}
