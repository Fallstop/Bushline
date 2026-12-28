package nz.bushline.shared.watch

import nz.bushline.shared.geo.NztmPoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A place a line may pass. [id] is what the watch knows it by, or 0. [flags] are those of a stop. [along]: where the line passes it, if that is known. */
data class WatchSpot(val kind: Int, val id: Long, val name: String, val at: NztmPoint, val flags: Int = 0, val along: Double? = null)

internal fun apart(a: NztmPoint, b: NztmPoint): Double {
    val dx = b.easting - a.easting
    val dy = b.northing - a.northing
    return sqrt(dx * dx + dy * dy)
}

/** The stops of a line, by the rules of pebble/app/phone/stops.ts: WatchLineTest holds both to the same golden routes. */
internal object WatchStops {
    private const val REACH_M = 150.0
    /** Around the end a stay counts from further off: the track often stops short of it. */
    const val FINISH_M = 200.0
    /** Along the line: a hut and its campsite are one stop. */
    private const val SAME_M = 150.0
    private const val SAME_PASS_M = 25.0
    private const val AT_END_M = 60.0
    private const val ASIDE_M = 100.0
    private val RANK = listOf(WatchRoute.HUT, WatchRoute.CAMPSITE, WatchRoute.SHELTER, WatchRoute.WAYPOINT)

    private class Pass(val away: Double, val along: Double)
    private class Stop(val spot: WatchSpot, pass: Pass) {
        val rank = RANK.indexOf(spot.kind)
        val aside = spot.id != 0L && pass.away > ASIDE_M
        var along = pass.along
    }

    /** The first pass of a line by a point that is about as close as any. */
    private fun pass(line: List<NztmPoint>, p: NztmPoint): Pass? {
        var along = 0.0
        var least = REACH_M
        val near = ArrayList<Pass>()
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            val length = apart(a, b)
            if (min(a.easting, b.easting) - p.easting <= REACH_M && p.easting - max(a.easting, b.easting) <= REACH_M &&
                min(a.northing, b.northing) - p.northing <= REACH_M && p.northing - max(a.northing, b.northing) <= REACH_M) {
                val dx = b.easting - a.easting
                val dy = b.northing - a.northing
                val part = if (length == 0.0) 0.0
                    else (((p.easting - a.easting) * dx + (p.northing - a.northing) * dy) / (length * length)).coerceIn(0.0, 1.0)
                val away = apart(NztmPoint(a.easting + dx * part, a.northing + dy * part), p)
                if (away <= REACH_M) near += Pass(away, along + length * part)
                least = min(least, away)
            }
            along += length
        }
        var first: Pass? = null
        for (pass in near) {
            if (first == null) { if (pass.away <= least + SAME_PASS_M) first = pass }
            else if (pass.along - first.along > 2 * REACH_M) break
            else if (pass.away < first.away) first = pass
        }
        return first
    }

    /** What [line], of [metres], passes, in order, and where it ends: a stay there, or else [finish]. */
    fun along(line: List<NztmPoint>, metres: Double, loop: Boolean, spots: List<WatchSpot>, finish: String): List<WatchRoute.Stop> {
        val found = ArrayList<Stop>()
        var ending = finish
        var last: Stop? = null
        for (spot in spots) {
            val away = apart(spot.at, line.last())
            val ends = !loop && spot.kind != WatchRoute.WAYPOINT && away <= FINISH_M && away < apart(spot.at, line.first())
            val stop = Stop(spot, spot.along?.let { Pass(0.0, it) } ?: pass(line, spot.at) ?: if (ends) Pass(away, metres) else continue)
            if (ends) {
                // Passed on the way as well, it is still where the walk ends.
                if (metres - stop.along > FINISH_M) stop.along = metres
                val best = last
                if (best == null || stop.rank < best.rank || stop.rank == best.rank && away < apart(best.spot.at, line.last())) last = stop
            }
            // A place marked at the very end is its name.
            if (spot.kind == WatchRoute.WAYPOINT && metres - stop.along < AT_END_M) ending = spot.name
            else found += stop
        }
        val until = if (last == null) metres else last.along - SAME_M
        val kept = ArrayList<Stop>()
        for (stop in found.sortedWith(compareBy({ it.rank }, { it.along }))) {
            if (stop === last || stop.along >= until) continue
            if (kept.none { abs(it.along - stop.along) < SAME_M && it.rank < stop.rank }) kept += stop
        }
        kept.sortBy { it.along }
        while (kept.size > WatchRoute.MOST_LISTED - 1) kept.removeAt(leastWorth(kept, metres))
        return kept.map { it.told(if (it.aside) WatchRoute.ASIDE else 0) } +
            (last?.told() ?: WatchRoute.Stop(metres, WatchRoute.FINISH, 0, ending))
    }

    private fun Stop.told(flags: Int = 0) = WatchRoute.Stop(along, spot.kind or spot.flags or flags, spot.id, spot.name)

    /** Of the least kind there is, the one with the others closest around it. */
    private fun leastWorth(stops: List<Stop>, metres: Double): Int {
        val least = stops.maxOf { it.rank }
        return stops.indices.filter { stops[it].rank == least }
            .minBy { (stops.getOrNull(it + 1)?.along ?: metres) - (stops.getOrNull(it - 1)?.along ?: 0.0) }
    }
}
