package nz.bushline.app.watch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.watch.WatchWriter
import java.util.concurrent.atomic.AtomicInteger

/** "Show on watch": brings the preview of a route to the watches that are there, opening the watch app if it must. */
class WatchShow(
    private val scope: CoroutineScope,
    /** Opens the watch app on every watch. False if none can be reached. */
    private val openApp: suspend () -> Boolean,
) {
    /** What is to be seen, as SHOW says it (pebble/docs/formats.md, "Messages"). */
    class Wish private constructor(private val from: Int, private val id: Int, private val name: String) {
        /** False if none can be reached. */
        internal val taken = CompletableDeferred<Boolean>()
        /** The links that it went over. */
        internal val over = HashSet<Any>()

        internal fun bytes() = WatchWriter().u8(from).i32(id).str8(name).done()

        companion object {
            private const val GUIDE = 0

            fun of(route: SavedRoute) = Wish(RouteTopic.SAVED, WatchRow.id(route), WatchWords.name(route.name))
            fun of(walk: RecordingSummary) = Wish(RouteTopic.WALKED, WatchRow.id(walk), WatchWords.name(WatchRow.name(walk)))
            /** The watch has this one from its phone script, and says "Not found" if that has another edition of the guide. */
            fun of(walk: GuideRef) = Wish(GUIDE, WatchStays.id(walk.id).toInt(), WatchWords.name(walk.name))
        }
    }

    private val state = MutableStateFlow<Wish?>(null)
    internal val wish = state.asStateFlow()
    /** How many watch apps are open and have spoken. */
    internal val open = AtomicInteger()

    /** Comes back once a watch has it. False if that takes too long, or cannot be. It goes on if nobody waits for it. */
    suspend fun show(wish: Wish): Boolean = scope.async { bring(wish) }.await()

    private suspend fun bring(wish: Wish): Boolean {
        // Nobody waits for the last one any more.
        state.getAndUpdate { wish }?.taken?.complete(true)
        val taken = open.get() > 0 && wish.taken(AT_ONCE_MS) || run {
            // The Pebble app may be slow to answer, or never do, and the watch opens all the same.
            scope.launch { if (withTimeoutOrNull(OPENS_MS) { openApp() } == false) wish.taken.complete(false) }
            wish.taken(OPENS_MS)
        }
        scope.launch {
            // Another watch may still be opening.
            if (taken) delay(OTHERS_MS)
            state.compareAndSet(wish, null)
        }
        return taken
    }

    private suspend fun Wish.taken(ms: Long) = withTimeoutOrNull(ms) { taken.await() } ?: false

    private companion object {
        const val AT_ONCE_MS = 4_000L
        const val OPENS_MS = 15_000L
        const val OTHERS_MS = 5_000L
    }
}

/** SHOW: what the user wants to see on the watch, once its app has spoken. A watch that has just opened it has nothing to draw on before. */
internal class ShowTopic(
    private val visit: CoroutineScope,
    /** Which watch this is. */
    private val link: Any,
    private val show: WatchShow,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var spoken = false

    override val answers get() = 0
    override val busy get() = false

    init { visit.launch { show.wish.collect { if (it != null) wake(true) } } }

    override fun heard(type: Int, body: ByteArray) {
        if (spoken) return
        spoken = true
        show.open.incrementAndGet()
        visit.coroutineContext.job.invokeOnCompletion { show.open.decrementAndGet() }
    }

    override fun next(): WatchMessage? {
        val wish = show.wish.value?.takeIf { spoken && link !in it.over } ?: return null
        return WatchMessage(WatchLink.TELL_SHOW, wish.bytes()) {
            wish.over += link
            wish.taken.complete(true)
        }
    }
}
