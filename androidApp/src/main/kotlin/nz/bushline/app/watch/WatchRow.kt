package nz.bushline.app.watch

import nz.bushline.app.library.WristThings
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.watch.WatchLine
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WatchWriter
import java.time.ZoneId
import java.util.zip.CRC32
import kotlin.math.roundToInt

/** One of Bushline's own in a list of the watch: "A place" in pebble/docs/formats.md, worded as the phone script words its own. */
class WatchRow(val id: Int, private val kind: Int, private val start: LatLon?, val name: String, val note: String) {
    fun bytes(): ByteArray {
        // Without a place the watch says nothing of how far away it is.
        val at = start?.let(Nztm::forward)?.takeIf(WalkRoutes::onGrid)
        return WatchWriter().i32(id).u8(kind).u8(LINE or WatchLink.APP).i32(at?.easting?.roundToInt() ?: 0).i32(at?.northing?.roundToInt() ?: 0)
            .i16(NO_HEIGHT).str8(WatchLine.shorten(name, NAME)).str8(note).done()
    }

    companion object {
        private const val ROUTE = 12
        private const val RECORDED = 13
        /** A place's flag for where a line starts. */
        private const val LINE = 8
        private const val NO_HEIGHT = -32768
        /** Bytes that the watch has room for. */
        private const val NAME = 43
        private val DAYS = Regex("""^(.*), ((?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) \d+ (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)(?:, \d\d:\d\d)?)$""")

        /** What the watch knows a saved route by: one that came from there by the id that it has there. Never 0 for the others. */
        fun id(route: SavedRoute): Int = WristThings.routeOf(route.id) ?: CRC32().run {
            update(route.id.toByteArray())
            value.toInt().takeIf { it != 0 } ?: 1
        }

        /** What the watch knows a recorded walk by: when it began, in seconds. */
        fun id(walk: RecordingSummary): Int = (walk.startedMillis / 1000).toInt()

        /** [made] is the route as the watch gets it, or null while that is not there. */
        fun of(route: SavedRoute, made: WatchRoute?): WatchRow {
            val start = route.archive?.outline?.firstOrNull()?.firstOrNull() ?: route.waypoints.firstOrNull()
            return WatchRow(id(route), ROUTE, start?.latLon, WatchWords.plain(route.name).ifEmpty { "Route" },
                listOfNotNull(WatchWords.distance(made?.metres ?: route.length), made?.minutes?.let(WatchWords::walk)).joinToString())
        }

        /** With its day, which tells two walks from one hut apart, and the time as well where [others] have the same name and day. */
        fun of(walk: RecordingSummary, others: List<RecordingSummary>, zone: ZoneId = ZoneId.systemDefault()): WatchRow {
            val (name, told) = parted(walk)
            fun day(one: RecordingSummary) = WatchWords.day(one.startedMillis, zone)
            val twice = told == null && others.any { it !== walk && parted(it).first == name && day(it) == day(walk) }
            val day = told ?: if (twice) "${day(walk)}, ${WatchWords.time(walk.startedMillis, zone)}" else day(walk)
            val figures = listOf(day, WatchWords.distance(walk.distance), WatchWords.elapsed(maxOf(0, walk.endedMillis - walk.startedMillis) / 1000))
            // No room for more.
            val note = figures.take(if (':' in day) 2 else 3).joinToString()
            val start = walk.index?.outline?.firstOrNull()?.firstOrNull() ?: walk.runs.firstOrNull()?.firstOrNull()?.at
            return WatchRow(id(walk), RECORDED, start, name, note)
        }

        /** The name of [walk] as its row has it. */
        fun name(walk: RecordingSummary): String = parted(walk).first

        /** The name of a walk, and the day if that is at the end of it, as in those that a watch recorded. */
        private fun parted(walk: RecordingSummary): Pair<String, String?> {
            val title = WatchWords.plain(walk.title).ifEmpty { "Walk" }
            return DAYS.matchEntire(title)?.destructured?.let { (name, day) -> name to day } ?: (title to null)
        }
    }
}
