package nz.bushline.shared.offline

import nz.bushline.shared.tileapi.Point
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** An unclosed ring. Each completed gesture is one edit, independent of how
 * many pointer samples arrived while moving the vertex. */
class DrawnBoundary private constructor(
    val points: List<Point>, private val past: List<List<Point>>, private val future: List<List<Point>>,
) {
    constructor() : this(emptyList(), emptyList(), emptyList())

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    val full get() = points.size >= LIMIT
    val problem = validate(points)

    fun add(p: Point) = if (full || p in points) this else commit(points + p)
    fun move(index: Int, p: Point) = if (index !in points.indices) this else commit(points.toMutableList().apply { set(index, p) })
    fun remove(index: Int) = if (index !in points.indices) this else commit(points.toMutableList().apply { removeAt(index) })
    fun undo() = if (!canUndo) this else DrawnBoundary(past.last(), past.dropLast(1), future + listOf(points))
    fun redo() = if (!canRedo) this else DrawnBoundary(future.last(), past + listOf(points), future.dropLast(1))

    private fun commit(next: List<Point>): DrawnBoundary {
        if (next == points) return this
        return DrawnBoundary(next, past.takeLast(LIMIT - 1) + listOf(points), emptyList())
    }

    enum class Problem { TOO_FEW, TOO_SMALL, CROSSED, DATELINE }

    companion object {
        const val LIMIT = 64

        /** An existing measured outline is a starting shape, with no invented undo history. */
        fun from(points: List<Point>): DrawnBoundary {
            require(points.size <= LIMIT)
            return DrawnBoundary(points.toList(), emptyList(), emptyList())
        }

        /** Use the same projection as the map and archive selector, including
         * the closing edge. Touching a non-neighbour counts as a crossing. */
        fun validate(points: List<Point>): Problem? {
            val n = points.size
            if (n < 3) return Problem.TOO_FEW
            if (points.maxOf { it.lon } - points.minOf { it.lon } >= 180) return Problem.DATELINE
            if (points.distinct().size != n) return Problem.CROSSED
            val v = points.map(::merc)
            for (i in 0 until n) {
                val a = v[i]
                val b = v[(i + 1) % n]
                for (j in i + 2 until n) {
                    if (i == 0 && j == n - 1) continue
                    if (crosses(a, b, v[j], v[(j + 1) % n])) return Problem.CROSSED
                }
            }
            return if (AreaGeometry.size(points).areaKm2 < 1e-6) Problem.TOO_SMALL else null
        }

        private fun crosses(a: Merc, b: Merc, c: Merc, d: Merc): Boolean {
            if (max(min(a.x, b.x), min(c.x, d.x)) > min(max(a.x, b.x), max(c.x, d.x)) ||
                max(min(a.y, b.y), min(c.y, d.y)) > min(max(a.y, b.y), max(c.y, d.y))) return false
            fun side(u: Merc, v: Merc, w: Merc): Int {
                val x = (v.x - u.x) * (w.y - u.y)
                val y = (v.y - u.y) * (w.x - u.x)
                return if (abs(x - y) <= (abs(x) + abs(y)) * 1e-12) 0 else x.compareTo(y)
            }
            return side(a, b, c) * side(a, b, d) <= 0 && side(c, d, a) * side(c, d, b) <= 0
        }
    }
}
