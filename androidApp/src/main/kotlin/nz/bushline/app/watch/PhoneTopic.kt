package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nz.bushline.app.watch.WatchLink.Companion.ASK_PHONE

/** PHONE: the walk that this phone records, said whenever it changes, and what the watch wants done with it. */
internal class PhoneTopic(
    private val visit: CoroutineScope,
    private val walk: WatchWalk,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var said: WalkNow? = null
    private var saidAt = 0L
    /** How often the watch has waited for it, however little has changed, and how many of those are behind us. */
    private var wanted = 0
    private var given = 0
    /** How many things the watch wants done that are not yet. Nothing is said meanwhile: it could be taken for the answer. */
    private var doing = 0
    private var refused = false
    private var later: Job? = null

    init {
        visit.launch {
            var last: WalkNow? = null
            walk.changes.collect {
                val now = walk.now()
                wake(now?.only(last) != true)
                last = now
            }
        }
    }

    override val answers get() = walk.now()?.let { 1 shl ASK_PHONE }
    override val busy get() = doing > 0

    override fun greeted() { wanted++ }

    override fun heard(type: Int, body: ByteArray) {
        if (type != ASK_PHONE or WatchLink.APP) return
        val what = body.firstOrNull()?.toInt() ?: SAY
        if (what !in PAUSE..END || body.size < 5) { wanted++; return }
        val from = clock()
        doing++
        visit.launch {
            val done = walk.steer(what, WatchLink.int(body, 1))
            log("PHONE $what: ${if (done) "done" else "only on this phone"}, in ${clock() - from} ms")
            doing--
            if (done) wanted++ else refused = true
            wake(false)
        }
    }

    override fun next(): WatchMessage? {
        if (doing > 0) return null
        if (refused) return WatchMessage.sorry(ASK_PHONE, WatchMessage.ON_PHONE) { refused = false }
        val now = walk.now() ?: return null
        val wish = wanted
        if (wish == given) {
            if (now == said) return null
            val rest = saidAt + METRES_MS - clock()
            if (now.only(said) && rest > 0) return null.also { sayLater(rest) }
        }
        return WatchMessage(WatchLink.TELL_PHONE, now.bytes()) {
            said = now
            saidAt = clock()
            given = wish
        }
    }

    private fun sayLater(rest: Long) {
        if (later?.isActive != true) later = visit.launch { delay(rest); wake(false) }
    }

    companion object {
        const val SAY = 0
        const val PAUSE = 1
        const val CARRY_ON = 2
        const val END = 3
        private const val METRES_MS = 12_000L
    }
}
