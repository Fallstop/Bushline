package nz.bushline.shared.watch

import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.route.WalkingTime

/** A walk so far turned round, back to its start: "Way back" of pebble/app/phone/routes.ts. [runs] are those of a WalkTrail. */
class WayBack(private val runs: List<List<RecordedPoint>>) {
    private val grid = runs.map { run -> run.map { Nztm.forward(it.at) } }
    private val walked = WatchLine(grid.flatten(), grid.runningFold(0) { at, run -> at + run.size }.drop(1).dropLast(1)).settled(GATE_M).reversed()
    /** What there is to follow. */
    val line = walked.smoothed()

    /** At the walker's own pace. Null while there is nowhere to go back to. */
    fun route(ground: WatchGround?, spots: List<WatchSpot>): WatchRoute? {
        if (walked.points.size < 2 || line.length < 1) return null
        val route = line.route(WatchTold("Way back", metres = walked.length, spots = spots), ground)
        return WatchRoute(route.name, route.metres, route.climb, route.descent, route.minutes * pace(route), route.loop,
            route.points, route.heights, route.stops, route.marks)
    }

    /** How many times the usual time the way here took, without the rests and the gaps, or 1 while that is too short to tell. */
    private fun pace(back: WatchRoute): Double {
        var walked = 0.0
        var seconds = 0.0
        for ((run, points) in runs.zip(grid)) for (i in 1 until run.size) {
            val far = apart(points[i - 1], points[i])
            val took = (run[i].wallMillis - run[i - 1].wallMillis) / 1000.0
            walked += far
            // Slower than that is a rest.
            seconds += if (far * 6 >= took) took else far
        }
        if (walked < PACE_AFTER_M || seconds < PACE_AFTER_S) return 1.0
        val usual = WalkingTime.hours(back.metres, back.descent, back.climb) * 60
        return maxOf(FASTEST, seconds / 60 / (usual * minOf(1.0, walked / back.metres)))
    }

    private companion object {
        const val GATE_M = 15.0
        const val PACE_AFTER_M = 500.0
        const val PACE_AFTER_S = 600.0
        const val FASTEST = 0.6
    }
}
