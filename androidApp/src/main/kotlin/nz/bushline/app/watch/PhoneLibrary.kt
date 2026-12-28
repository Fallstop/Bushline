package nz.bushline.app.watch

import android.util.Log
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.library.LibraryStore
import nz.bushline.app.library.WristThings
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WristWalk
import nz.bushline.shared.watch.saved

/** The Library of this phone, as a watch sees it. Nothing here is called on the main thread. */
class PhoneLibrary(private val library: LibraryStore, private val routes: WalkRoutes, private val now: () -> Long = System::currentTimeMillis) : WatchLibrary {
    override val ready get() = library.listed
    override val number get() = library.number
    override suspend fun count() = library.count()

    private val walks get() = library.walks.value.filter { it.finished && it.fixCount > 0 }

    override suspend fun rows(): List<WatchRow> {
        val newest = (library.state.value.routes + walks).sortedByDescending { if (it is SavedRoute) it.updatedMillis else (it as RecordingSummary).startedMillis }.take(ListTopic.MOST)
        val made = made(newest.filterIsInstance<SavedRoute>())
        val listed = newest.filterIsInstance<RecordingSummary>()
        return newest.map { if (it is SavedRoute) WatchRow.of(it, made[it.id]) else WatchRow.of(it as RecordingSummary, listed) }
    }

    /**
     * The routes as the watch will get them, for a row says the same distance and time. One after another: their heights are read so, and each
     * waits only a while for its own. Those that a list cannot wait for are there the next time. A large one is not opened for it.
     */
    private suspend fun made(saved: List<SavedRoute>): Map<String, WatchRoute> = HashMap<String, WatchRoute>().also { made ->
        withTimeoutOrNull(TIMES_MS) {
            for (route in saved) if (route.archive == null) routes.saved(route) { it }?.let { made[route.id] = WatchRoute.decode(it) }
        }
    }

    override suspend fun route(from: Int, id: Int): WalkRoute {
        val blob = if (from == RouteTopic.SAVED) {
            routes.saved(library.state.value.routes.firstOrNull { WatchRow.id(it) == id } ?: return gone, library::open)
        } else {
            routes.walked(walks.firstOrNull { WatchRow.id(it) == id } ?: return gone) { library.open(it) }
        }
        return if (blob == null) WalkRoute.None(WatchMessage.NO_WAY) else WalkRoute.Found(blob)
    }

    private val gone = WalkRoute.None(WatchMessage.GONE)

    override suspend fun has(gift: Gift) = library.has(if (gift.kind == Gift.WALK) WristThings.walkId(gift.start) else WristThings.routeId(gift.id))

    override suspend fun take(gift: Gift, bytes: ByteArray): Taken {
        if (bytes[0].toInt() != if (gift.kind == Gift.WALK) WristWalk.VERSION else WatchRoute.VERSION) {
            // Its bytes are kept for a later version of this app.
            Log.w(TAG, "$gift is written in a way that is not known here")
            return Taken.LATER
        }
        val kept = try {
            if (gift.kind == Gift.WALK) {
                val walk = WristWalk.decode(bytes)
                require(gift.start > 0 && walk.points.all { it.time > 0 && WalkRoutes.onGrid(it.at) }) { "It lies outside of time or New Zealand" }
                library.takeWalk(gift.start, walk)
            } else {
                val route = WatchRoute.decode(bytes)
                require(route.points.indices.step(2).all { WalkRoutes.onGrid(NztmPoint(route.points[it], route.points[it + 1])) }) { "It lies outside New Zealand" }
                library.takeRoute(route.saved(WristThings.routeId(gift.id), now()))
            }
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Nothing can be made of $gift", e)
            return Taken.NEVER
        }
        return if (kept) Taken.YES else Taken.LATER
    }

    /** A walk's id is when it began. */
    private val Gift.start get() = id.toLong() and 0xffffffffL

    private companion object {
        const val TAG = "Watch"
        const val TIMES_MS = 1_500L
    }
}
