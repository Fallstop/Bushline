package nz.bushline.shared.watch

import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * A route as the watch follows it: pebble/docs/formats.md, "Route". The twin of pebble/common/phone/route.ts,
 * which it matches to the byte (WatchRouteTest reads the same golden files). Points are NZTM metres, x and y in turn.
 */
class WatchRoute(
    val name: String, val metres: Double, val climb: Double, val descent: Double, val minutes: Double, val loop: Boolean,
    val points: DoubleArray, val heights: List<Double> = emptyList(), val stops: List<Stop> = emptyList(), val marks: List<Mark> = emptyList(),
) {
    /** [kind] is one of those below, with what there is to warn of. [id] is the place's, or 0. */
    data class Stop(val along: Double, val kind: Int, val id: Long, val name: String)
    data class Mark(val from: Double, val to: Double, val kind: Int)

    init {
        require(points.size >= 4 && points.size % 2 == 0) { "A route needs two points" }
        require(heights.isEmpty() || heights.size == HEIGHTS)
        require(stops.size <= MOST_LISTED)
    }

    /** With every point as given, or null when that is too long. */
    fun encode(): ByteArray? = write(points, null)

    /** Simplified to 5 m, or as much more as it takes to fit. Null when nothing up to [coarsest] metres does. */
    fun encodeSimplified(coarsest: Double = 1000.0): ByteArray? {
        val worth = worths(points, SIMPLIFY)
        val whole = alongs(points, metres)
        var tolerance = SIMPLIFY
        while (tolerance <= coarsest) {
            val kept = worth.indices.filter { worth[it] > tolerance }
            write(DoubleArray(2 * kept.size) { points[2 * kept[it / 2] + it % 2] }, DoubleArray(kept.size) { whole[kept[it]] })?.let { return it }
            tolerance *= 1.25
        }
        return null
    }

    private fun write(xy: DoubleArray, whole: DoubleArray?): ByteArray? {
        val n = xy.size / 2
        if (n > MOST_POINTS) return null
        val at = LongArray(xy.size) { xy[it].roundToLong() }
        fun middle(axis: Int): Long {
            var low = Long.MAX_VALUE
            var high = Long.MIN_VALUE
            for (i in axis until at.size step 2) { low = minOf(low, at[i]); high = maxOf(high, at[i]) }
            return (low + high).floorDiv(2L)
        }
        val origin = longArrayOf(middle(0), middle(1))
        var shift = -1
        var units: IntArray
        do {
            shift++
            units = IntArray(at.size) { ((at[it] - origin[it % 2]).toDouble() / (1 shl shift)).roundToInt() }
        } while (units.any { it !in -32768..32767 })
        require(units.indices.any { units[it] != units[it % 2] } && metres.roundToLong() > 0) { "This route goes nowhere" }

        var (tall, stay, mark) = Triple(heights, stops, fewer(marks))
        if (whole != null) {
            val drawn = alongs(DoubleArray(units.size) { units[it].toDouble() }, metres)
            stay = stay.map { it.copy(along = moved(it.along, whole, drawn)) }
            mark = mark.map { Mark(moved(it.from, whole, drawn), moved(it.to, whole, drawn), it.kind) }
            tall = tall.indices.map { i ->
                val f = moved(metres * i / (HEIGHTS - 1), drawn, whole) / metres * (HEIGHTS - 1)
                val low = minOf(floor(f).toInt(), HEIGHTS - 2)
                heights[low] + (heights[low + 1] - heights[low]) * (f - low)
            }
        }
        val out = WatchWriter().u8(VERSION).u8((if (tall.isEmpty()) 0 else 1) or (if (loop) 2 else 0)).str8(name, 40).u32(metres.roundToLong())
        for (figure in doubleArrayOf(climb, descent, minutes)) out.u16(minOf(65535L, figure.roundToLong()).toInt())
        out.u8(shift).i32(origin[0].toInt()).i32(origin[1].toInt()).u16(n)
        for (i in units.indices) out.zigzag(units[i] - if (i < 2) 0 else units[i - 2])
        out.u8(tall.size)
        for (h in tall) out.i16(h.roundToInt())
        out.u8(stay.size)
        for (s in stay) out.u32(s.along.roundToLong()).u8(s.kind).u32(s.id).str8(s.name, 30)
        out.u8(mark.size)
        for (m in mark) out.u32(m.from.roundToLong()).u32(m.to.roundToLong()).u8(m.kind)
        return if (out.size > MOST_BYTES) null else out.done()
    }

    companion object {
        // Kinds of stops, and of marks.
        const val HUT = 0
        const val CAMPSITE = 1
        const val SHELTER = 10
        const val WAYPOINT = 14
        const val FINISH = 15
        const val CLOSED = 1
        const val NO_TRACK = 2
        // With the kind of a stop: it is closed, has an alert, or lies off the line.
        const val IS_CLOSED = 0x80
        const val HAS_ALERT = 0x40
        const val ASIDE = 0x20

        const val HEIGHTS = 128
        const val MOST_LISTED = 24
        const val VERSION = 1
        private const val MOST_BYTES = 4096
        private const val MOST_POINTS = 900
        private const val SIMPLIFY = 5.0

        /** What [encode] made. Throws an IllegalArgumentException if it is damaged. */
        fun decode(blob: ByteArray): WatchRoute = with(WatchReader(blob)) {
            require(u8() == VERSION) { "A route of another version" }
            val loop = u8() and 2 != 0
            val name = str8()
            val figures = DoubleArray(4) { if (it == 0) u32().toDouble() else u16().toDouble() }
            val unit = 1L shl u8()
            val at = longArrayOf(i32().toLong(), i32().toLong())
            val points = DoubleArray(2 * u16()) { i ->
                at[i % 2] += zigzag() * unit
                at[i % 2].toDouble()
            }
            val route = WatchRoute(name, figures[0], figures[1], figures[2], figures[3], loop, points, List(u8()) { i16().toDouble() },
                List(u8()) { Stop(u32().toDouble(), u8(), u32(), str8()) }, List(u8()) { Mark(u32().toDouble(), u32().toDouble(), u8()) })
            require(left == 0) { "There is more than a route" }
            route
        }

        /** Metres along to each point, scaled to [metres] in all. hypot may differ from engine to engine; this may not. */
        internal fun alongs(xy: DoubleArray, metres: Double): DoubleArray {
            val all = DoubleArray(xy.size / 2)
            for (i in 1 until all.size) {
                val dx = xy[2 * i] - xy[2 * i - 2]
                val dy = xy[2 * i + 1] - xy[2 * i - 1]
                all[i] = all[i - 1] + sqrt(dx * dx + dy * dy)
            }
            val sum = all.last()
            for (i in all.indices) all[i] = if (sum == 0.0) 0.0 else all[i] * metres / sum
            return all
        }

        /** A distance along one line as that along another, whose points [from] and [to] give in turn. */
        private fun moved(along: Double, from: DoubleArray, to: DoubleArray): Double {
            var low = 0
            var high = from.size - 1
            while (high - low > 1) {
                val mid = (low + high) / 2
                if (from[mid] <= along) low = mid else high = mid
            }
            val span = from[high] - from[low]
            return if (span == 0.0) to[low] else to[low] + (to[high] - to[low]) * minOf(1.0, (along - from[low]) / span)
        }

        /** For each point, the tolerance at which Douglas-Peucker drops it, or 0 if that is under [least]. */
        private fun worths(xy: DoubleArray, least: Double): DoubleArray {
            val last = xy.size / 2 - 1
            val worth = DoubleArray(last + 1)
            worth[0] = Double.POSITIVE_INFINITY
            worth[last] = Double.POSITIVE_INFINITY
            val todo = ArrayDeque(listOf(Triple(0, last, Double.POSITIVE_INFINITY)))
            while (todo.isNotEmpty()) {
                val (a, b, limit) = todo.removeLast()
                val x0 = xy[2 * a]
                val y0 = xy[2 * a + 1]
                val dx = xy[2 * b] - x0
                val dy = xy[2 * b + 1] - y0
                val square = dx * dx + dy * dy
                var furthest = least * least
                var at = 0
                for (i in a + 1 until b) {
                    var x = xy[2 * i] - x0
                    var y = xy[2 * i + 1] - y0
                    val along = x * dx + y * dy
                    if (along >= square) { x -= dx; y -= dy }
                    else if (along > 0) { x -= along / square * dx; y -= along / square * dy }
                    val apart = x * x + y * y
                    if (apart > furthest) { furthest = apart; at = i }
                }
                if (at == 0) continue
                worth[at] = minOf(limit, sqrt(furthest))
                todo += Triple(a, at, worth[at])
                todo += Triple(at, b, worth[at])
            }
            return worth
        }

        /** Joins the closest marks of a kind until a route can list them all: too much is marked, never too little. */
        private fun fewer(marks: List<Mark>): List<Mark> {
            val out = marks.sortedWith(compareBy({ it.kind }, { it.from })).toMutableList()
            while (out.size > MOST_LISTED) {
                val next = (1 until out.size).filter { out[it].kind == out[it - 1].kind }.minBy { out[it].from - out[it - 1].to }
                out[next - 1] = out[next - 1].copy(to = out[next].to)
                out.removeAt(next)
            }
            return out.sortedBy { it.from }
        }
    }
}
