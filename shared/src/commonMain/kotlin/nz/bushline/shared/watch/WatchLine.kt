package nz.bushline.shared.watch

import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.route.WalkingTime
import kotlin.math.abs

/** What the ground does along a line: metres up and down, and [WatchRoute.HEIGHTS] heights evenly along it, both ends included. */
class WatchGround(val climb: Double, val descent: Double, val heights: List<Double>)

/** What is known of a line. [metres] is the length already told of it, which stands if the line's own is within a seventh. */
class WatchTold(
    val name: String, val metres: Double? = null, val marks: List<WatchRoute.Mark> = emptyList(), val spots: List<WatchSpot> = emptyList(),
    /** Whether it may be one that comes back to its start. */
    val loops: Boolean = false, val finish: String = FINISH,
) {
    internal companion object { const val FINISH = "Finish" }
}

/** A line on the grid for the watch to follow, by the rules of pebble/app/phone/lines.ts. [breaks]: the points that start afresh after a gap. */
class WatchLine(val points: List<NztmPoint>, val breaks: List<Int> = emptyList()) {
    val length = points.zipWithNext(::apart).sum()

    fun reversed() = WatchLine(points.asReversed(), breaks.map { points.size - it }.asReversed())

    /** Without the points under [gate] metres from the last one kept, so that a rest or a shaky fix adds no distance. */
    fun settled(gate: Double): WatchLine {
        val out = ArrayList<NztmPoint>()
        val fresh = ArrayList<Int>()
        val starts = breaks.toSet()
        points.forEachIndexed { i, point ->
            val ends = i == points.lastIndex || i + 1 in starts
            if (i > 0 && i !in starts && !ends && apart(out.last(), point) < gate) return@forEachIndexed
            if (i in starts) fresh += out.size
            out += point
        }
        return WatchLine(out, fresh)
    }

    /** Each point drawn towards its neighbours: a fix strays one way and the next another, and a path does not. */
    fun smoothed(): WatchLine {
        val starts = breaks.toSet()
        return WatchLine(points.mapIndexed { i, at ->
            if (i == 0 || i == points.lastIndex || i in starts || i + 1 in starts) return@mapIndexed at
            val a = points[i - 1]
            val b = points[i + 1]
            NztmPoint((a.easting + 2 * at.easting + b.easting) / 4, (a.northing + 2 * at.northing + b.northing) / 4)
        }, breaks)
    }

    /** With all there is to say of it. Its distances and marks are along this line, whatever [WatchTold.metres] says. */
    fun route(told: WatchTold, ground: WatchGround? = null): WatchRoute {
        val loop = told.loops && points.size > 2 && apart(points.first(), points.last()) < LOOP_M && length > 4 * LOOP_M
        val line = if (loop) WatchLine(points + points.first(), breaks) else this
        val metres = told.metres?.takeIf { abs(it / line.length - 1) < 1.0 / 7 } ?: line.length
        val scale = metres / line.length
        val climb = ground?.climb ?: 0.0
        val descent = ground?.descent ?: 0.0
        return WatchRoute(
            told.name, metres, climb, descent, WalkingTime.hours(metres, climb, descent) * 60, loop,
            DoubleArray(2 * line.points.size) { line.points[it / 2].run { if (it % 2 == 0) easting else northing } }, ground?.heights.orEmpty(),
            WatchStops.along(line.points, line.length, loop, told.spots, told.finish).map { it.copy(along = it.along * scale, name = shorten(it.name, STOP_NAME)) },
            (told.marks + line.gaps()).map { WatchRoute.Mark(it.from * scale, it.to * scale, it.kind) },
        )
    }

    private fun gaps(): List<WatchRoute.Mark> {
        val starts = breaks.toSet()
        var along = 0.0
        return (1 until points.size).mapNotNull { i ->
            val from = along
            along += apart(points[i - 1], points[i])
            WatchRoute.Mark(from, along, WatchRoute.NO_TRACK).takeIf { i in starts && along - from >= GAP_M }
        }
    }

    companion object {
        /** How far from a line a place may be to be a stop on it, or its end. */
        const val REACH_M = WatchStops.FINISH_M
        /** A shorter one, as when a walk was paused for lunch, is nothing to warn of. */
        private const val GAP_M = 100.0
        private const val LOOP_M = 50.0
        /** Bytes. */
        private const val STOP_NAME = 30
        /** For the fixes of a phone or a watch. */
        private const val FIX_GATE_M = 15.0
        private val BRACKETS = Regex("""\s*\([^)]*\)""")
        private val LAST_WORDS = Regex("""(?:\s+(?:to|and|of|the|via|from|-))*\s+\S*$""", RegexOption.IGNORE_CASE)
        private val LOOSE_END = Regex("[,:-]+$")

        /** The line of a walk that was recorded in [runs], with a gap from each to the next. */
        fun walked(runs: List<List<NztmPoint>>): WatchLine =
            WatchLine(runs.flatten(), runs.runningFold(0) { at, run -> at + run.size }.drop(1).dropLast(1)).settled(FIX_GATE_M)

        /** [name] within [limit] bytes: without what is in brackets, then without the last words. */
        fun shorten(name: String, limit: Int): String {
            fun long(text: String) = text.encodeToByteArray().size > limit
            var short = if (long(name)) name.replace(BRACKETS, "") else name
            while (long(short)) {
                val end = LAST_WORDS.find(short) ?: break
                short = short.substring(0, end.range.first).replace(LOOSE_END, "")
            }
            return short
        }
    }
}
