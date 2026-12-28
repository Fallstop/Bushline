package nz.bushline.app.watch

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.shared.elevation.DemProfile
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.watch.WatchGround
import nz.bushline.shared.watch.WatchLine
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WatchSpot
import nz.bushline.shared.watch.WatchTold
import nz.bushline.shared.watch.WayBack
import java.util.zip.CRC32
import kotlin.math.abs

/** The lines this phone has for a watch to follow, as Route blobs (pebble/docs/formats.md): what it follows itself, and the way back. */
class WalkRoutes(
    private val scope: CoroutineScope,
    private val stays: WatchStays,
    /** The ground along a line, and what that is the line of if it is followed, or null unless this phone has all of it. */
    private val profile: suspend (line: List<LatLon>, section: SectionDefinition?) -> DemProfile?,
    /** Milliseconds. */
    private val clock: () -> Long,
) {
    /** [whole] if there was nothing this phone may have more of later. */
    private class Made(val id: Int, val blob: ByteArray?, val whole: Boolean, val at: Long)

    private val making = Mutex()
    @Volatile private var made: Made? = null
    @Volatile private var preparing = 0

    /** Makes the route of [section] before it is asked for. */
    fun prepare(id: Int, section: SectionDefinition, title: String) {
        if (preparing == id) return
        preparing = id
        scope.launch(Dispatchers.Default) { planned(id, section, title) }
    }

    /** [section] in the direction it is followed, or null if it goes nowhere or lies abroad. It is made once, and again only for what was not here yet. */
    suspend fun planned(id: Int, section: SectionDefinition, title: String): ByteArray? = making.withLock {
        made?.takeIf { it.id == id && (it.whole || clock() - it.at < AGAIN_MS) }
            ?: (orNull { make(id, section, title) } ?: Made(id, null, whole = false, clock())).also { made = it }
    }.blob

    private suspend fun make(id: Int, section: SectionDefinition, title: String) = withContext(Dispatchers.Default) {
        val way = SectionChoice.line(section)
        val line = WatchLine(way.map(Nztm::forward))
        if (!onGrid(line)) return@withContext Made(id, null, whole = true, clock())
        val reading = async { groundOf(way, section) }
        val near = stays.near(way)
        val ground = reading.await()
        val metres = section.endMetres - section.startMetres
        val scale = if (metres > 0) line.length / metres else 0.0
        val told = WatchTold(WatchWords.name(title), metres, marks(section, scale), near.spots + points(section, scale), loops = true)
        Made(id, encoded { line.route(told, ground) }, ground != null && near.whole, clock())
    }

    private fun marks(section: SectionDefinition, scale: Double) = section.marks.flatMap { mark ->
        val ends = listOf(mark.start, mark.end).map { section.travelledAt(it.coerceIn(section.startMetres, section.endMetres)) * scale }
        if (ends[0] == ends[1]) return@flatMap emptyList()
        listOfNotNull(WatchRoute.CLOSED.takeIf { mark.closed }, WatchRoute.NO_TRACK.takeIf { mark.straight })
            .map { WatchRoute.Mark(ends.min(), ends.max(), it) }
    }

    /** What its maker named along the way. */
    private fun points(section: SectionDefinition, scale: Double) = section.points
        .filter { it.metres in section.startMetres..section.endMetres }
        .map { WatchSpot(WatchRoute.WAYPOINT, 0, WatchWords.plain(it.name), Nztm.forward(section.vertices[it.vertex].point), along = section.travelledAt(it.metres) * scale) }
        .filter { it.name.isNotEmpty() }

    /** Back to where the walk of [runs] began, or null while it has gone nowhere, or abroad. */
    suspend fun back(runs: List<List<RecordedPoint>>): ByteArray? = orNull {
        withContext(Dispatchers.Default) {
            val back = WayBack(runs)
            if (back.line.points.size < 2 || !onGrid(back.line)) return@withContext null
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

        /** Within 1500 km of the grid's middle, which takes in the Chathams. Lengths on it are wrong abroad, and in places without end. */
        private fun onGrid(line: WatchLine) = line.points.all { abs(it.easting - 1_600_000) < 1_500_000 && it.northing in 0.0..10_000_000.0 }

        /** Another whenever the line, its name or its direction is. Never 0. */
        fun id(section: SectionDefinition, title: String): Int = CRC32().run {
            update("${section.routeId}|${section.revision}|${section.partId}|${section.startMetres}|${section.endMetres}|${section.direction}|$title".toByteArray())
            value.toInt().takeIf { it != 0 } ?: 1
        }
    }
}
