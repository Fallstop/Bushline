package nz.bushline.app.watch

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.tracking.SavedLine
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.shared.elevation.DemProfile
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.watch.WatchGround
import nz.bushline.shared.watch.WatchLine
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WatchSpot
import nz.bushline.shared.watch.WatchTold
import nz.bushline.shared.watch.WayBack
import java.util.zip.CRC32

/** The lines this phone has for a watch to follow, as Route blobs (pebble/docs/formats.md): what it follows itself, the way back, and those of its Library. */
class WalkRoutes(
    private val scope: CoroutineScope,
    private val stays: WatchStays,
    /** The ground along a line, and what that is the line of if it is followed, or null unless this phone has all of it. */
    private val profile: suspend (line: List<LatLon>, section: SectionDefinition?) -> DemProfile?,
    /** Milliseconds. */
    private val clock: () -> Long,
) {
    /** [whole] if there was nothing this phone may have more of later. */
    private class Made(val blob: ByteArray?, val whole: Boolean, val at: Long)

    /** The last few, made or being made. */
    private val kept = object : LinkedHashMap<Any, Deferred<Made>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Any, Deferred<Made>>) = size > KEPT
    }
    @Volatile private var preparing = 0

    /** Makes the route of [section] before it is asked for. */
    fun prepare(id: Int, section: SectionDefinition, title: String) {
        if (preparing == id) return
        preparing = id
        begin(id) { make(title, listOf(section)) }
    }

    /** [section] in the direction it is followed, or null if it goes nowhere or lies abroad. */
    suspend fun planned(id: Int, section: SectionDefinition, title: String): ByteArray? = begin(id) { make(title, listOf(section)) }.await().blob

    /** A route of the Library from its first point to its last, over the gaps between its parts. [open] reads it if it is archived. */
    suspend fun saved(entry: SavedRoute, open: (SavedRoute) -> SavedRoute): ByteArray? = begin(entry.id to entry.updatedMillis) {
        val first = SavedLine.route(open(entry), near = null)?.saved ?: return@begin null
        make(entry.name, first.source.pieces.indices.map { (if (it == 0) first else first.source.select(it).saved)?.whole ?: return@begin null })
    }.await().blob

    /** A recorded walk in the direction it was walked. [open] reads it if it is long. */
    suspend fun walked(entry: RecordingSummary, open: (RecordingSummary) -> RecordingSummary): ByteArray? = begin(listOf(entry.id, entry.title, entry.endedMillis)) {
        val line = WatchLine.walked(open(entry).runs.map { run -> run.map { Nztm.forward(it.at) } }).smoothed()
        make(line, line.points.map(Nztm::inverse), null, WatchTold(WatchWords.name(entry.title), entry.distance, loops = true))
    }.await().blob

    /** It is made once, and again only for what was not here yet. Whoever waits for it can give up, and it is still made. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun begin(key: Any, make: suspend () -> Made?): Deferred<Made> = synchronized(kept) {
        kept[key]?.takeIf { !it.isCompleted || !it.isCancelled && it.getCompleted().run { whole || clock() - at < AGAIN_MS } }
            ?: scope.async(Dispatchers.Default) { orNull(make) ?: Made(null, whole = false, clock()) }.also { kept[key] = it }
    }

    /** Over all of [sections] in turn, with a gap from each to the next. */
    private suspend fun make(title: String, sections: List<SectionDefinition>): Made {
        val ways = sections.map(SectionChoice::line)
        val parts = ways.map { way -> way.map(Nztm::forward) }
        val marks = ArrayList<WatchRoute.Mark>()
        val spots = ArrayList<WatchSpot>()
        var from = 0.0
        for ((i, section) in sections.withIndex()) {
            if (i > 0) from += WatchLine(listOf(parts[i - 1].last(), parts[i].first())).length
            val metres = section.endMetres - section.startMetres
            val length = WatchLine(parts[i]).length
            val along = { at: Double -> from + if (metres > 0) section.travelledAt(at) * length / metres else 0.0 }
            marks += marks(section, along)
            spots += points(section, along)
            from += length
        }
        val told = WatchTold(WatchWords.name(title), sections.sumOf { it.endMetres - it.startMetres }, marks, spots, loops = true)
        return make(WatchLine(parts.flatten(), parts.runningFold(0) { at, part -> at + part.size }.drop(1).dropLast(1)), ways.flatten(), sections.first(), told)
    }

    /** [line] is [way] on the grid. One abroad is none, and stays so. */
    private suspend fun make(line: WatchLine, way: List<LatLon>, section: SectionDefinition?, told: WatchTold): Made = coroutineScope {
        if (!line.points.all(::onGrid)) return@coroutineScope Made(null, whole = true, clock())
        val reading = async { groundOf(way, section) }
        val near = stays.near(way)
        val ground = reading.await()
        val all = WatchTold(told.name, told.metres, told.marks, near.spots + told.spots, told.loops)
        Made(encoded { line.route(all, ground) }, ground != null && near.whole, clock())
    }

    /** [along] is where on the whole line a distance along this section is. */
    private fun marks(section: SectionDefinition, along: (Double) -> Double) = section.marks.flatMap { mark ->
        val ends = listOf(mark.start, mark.end).map { along(it.coerceIn(section.startMetres, section.endMetres)) }
        if (ends[0] == ends[1]) return@flatMap emptyList()
        listOfNotNull(WatchRoute.CLOSED.takeIf { mark.closed }, WatchRoute.NO_TRACK.takeIf { mark.straight })
            .map { WatchRoute.Mark(ends.min(), ends.max(), it) }
    }

    /** What its maker named along the way. */
    private fun points(section: SectionDefinition, along: (Double) -> Double) = section.points
        .filter { it.metres in section.startMetres..section.endMetres }
        .map { WatchSpot(WatchRoute.WAYPOINT, 0, WatchWords.plain(it.name), Nztm.forward(section.vertices[it.vertex].point), along = along(it.metres)) }
        .filter { it.name.isNotEmpty() }

    /** Back to where the walk of [runs] began, or null while it has gone nowhere, or abroad. */
    suspend fun back(runs: List<List<RecordedPoint>>): ByteArray? = orNull {
        withContext(Dispatchers.Default) {
            val back = WayBack(runs)
            if (back.line.points.size < 2 || !back.line.points.all(::onGrid)) return@withContext null
            val way = back.line.points.map(Nztm::inverse)
            val ground = async { groundOf(way, null) }
            val spots = stays.near(way).spots
            ground.await().let { encoded { back.route(it, spots) } }
        }
    }

    /** The heights can take a while to read, and the watch waits. Whoever asks again later has them. */
    private suspend fun groundOf(way: List<LatLon>, section: SectionDefinition?): WatchGround? {
        val reading = scope.async(Dispatchers.Default) { profile(way, section) }
        return withTimeoutOrNull(PATIENCE_MS) { orNull { reading.await() } }?.let(::ground)
    }

    /** A fault here would end the app, and the recording with it. The watch can do without what this makes. */
    private suspend fun <T> orNull(work: suspend () -> T?): T? = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Watch", "Cannot make a route", e)
        null
    }

    private fun ground(profile: DemProfile): WatchGround? {
        val last = WatchRoute.HEIGHTS - 1
        val heights = (0..last).map { profile.elevationAt(if (it == last) profile.length else profile.length * it / last) ?: return null }
        return WatchGround(profile.ascentMetres, profile.descentMetres, heights)
    }

    private fun encoded(route: () -> WatchRoute?): ByteArray? = try {
        route()?.encodeSimplified()
    } catch (_: IllegalArgumentException) {
        // Shorter than a metre, or all in one place.
        null
    }

    companion object {
        private const val PATIENCE_MS = 2_000L
        private const val AGAIN_MS = 10_000L
        /** More than there are in a list, which has the time that each of its routes takes. */
        private const val KEPT = 40

        /** Within 1500 km of the grid's middle, which takes in the Chathams. Lengths on it are wrong abroad, and in places without end. */
        internal fun onGrid(at: NztmPoint) = at.easting in 100_000.0..3_100_000.0 && at.northing in 0.0..10_000_000.0

        /** Another whenever the line, its name or its direction is. Never 0. */
        fun id(section: SectionDefinition, title: String): Int = CRC32().run {
            update("${section.routeId}|${section.revision}|${section.partId}|${section.startMetres}|${section.endMetres}|${section.direction}|$title".toByteArray())
            value.toInt().takeIf { it != 0 } ?: 1
        }
    }
}
