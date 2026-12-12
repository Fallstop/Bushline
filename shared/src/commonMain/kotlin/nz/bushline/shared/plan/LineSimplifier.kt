package nz.bushline.shared.plan

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import kotlin.math.cos

/**
 * Best-first Douglas–Peucker. Splitting the span with the largest residual error gives us a
 * hard vertex budget in one pass, even when thousands of bends have roughly the same height.
 * All work is in metres on a local plane with continuous longitude across the date line.
 */
internal class LineSimplifier(private val points: List<LatLon>) {
    private val x = DoubleArray(points.size)
    private val y = DoubleArray(points.size)
    private val queue = ArrayList<Span>()

    init {
        val origin = points.first()
        val metres = Geodesy.toRadians(1.0) * Geodesy.EARTH_RADIUS_M
        val scale = metres * cos(Geodesy.toRadians(origin.lat))
        for (i in 1 until points.size) {
            x[i] = x[i - 1] + Geodesy.longitudeDelta(points[i - 1].lon, points[i].lon) * scale
            y[i] = (points[i].lat - origin.lat) * metres
        }
    }

    fun select(limit: Int): IntArray {
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        var count = 2
        consider(0, points.lastIndex, 0)
        while (queue.isNotEmpty()) {
            val span = removeLargest()
            keep[span.pivot] = true
            if (++count == limit) break
            consider(span.a, span.pivot, span.skew)
            consider(span.pivot, span.b, span.skew)
        }
        val indices = IntArray(count)
        var at = 0
        for (i in keep.indices) if (keep[i]) indices[at++] = i
        return indices
    }

    private fun consider(a: Int, b: Int, skew: Int) {
        if (b - a < 2) return
        val ax = x[a]
        val ay = y[a]
        val dx = x[b] - ax
        val dy = y[b] - ay
        val squared = dx * dx + dy * dy
        val scale = if (squared == 0.0) 0.0 else 1.0 / squared
        var worst = 0.5 * 0.5 // squared metres
        var pivot = a
        val margin = (b - a) / 3
        var central = a
        var peak = 0.0
        for (i in a + 1 until b) {
            val px = x[i] - ax
            val py = y[i] - ay
            val t = ((px * dx + py * dy) * scale).coerceIn(0.0, 1.0)
            val ex = px - t * dx
            val ey = py - t * dy
            val error = ex * ex + ey * ey
            if (i - a >= margin && b - i >= margin && error > peak) {
                peak = error
                central = i
            }
            if (error > worst) {
                pivot = i
                worst = error
            }
        }
        if (pivot == a) return
        // Repeatedly peeling off one end of a sawtooth is quadratic. Prefer a comparable
        // bend in the middle third when a split is very skewed. Bound the chain even
        // on adversarial input. Both halves still compete in the same error queue.
        var nextSkew = 0
        if (minOf(pivot - a, b - pivot) * 8 < b - a) {
            if (peak >= .4 * worst) pivot = central
            else if (skew >= 3) pivot = a + (b - a) / 2
            else nextSkew = skew + 1
        }
        add(Span(a, b, pivot, worst, nextSkew))
    }

    /** Small max heap for common Kotlin. Prefer covering a wider interval on equal errors. */
    private class Span(val a: Int, val b: Int, val pivot: Int, val error: Double, val skew: Int) {
        fun before(other: Span) = error > other.error || error == other.error && b - a > other.b - other.a
    }

    private fun add(span: Span) {
        var i = queue.size
        queue.add(span)
        while (i > 0) {
            val parent = (i - 1) / 2
            if (!span.before(queue[parent])) break
            queue[i] = queue[parent]
            i = parent
        }
        queue[i] = span
    }

    private fun removeLargest(): Span {
        val top = queue.first()
        val last = queue.removeAt(queue.lastIndex)
        if (queue.isEmpty()) return top
        var i = 0
        while (true) {
            var child = 2 * i + 1
            if (child >= queue.size) break
            if (child + 1 < queue.size && queue[child + 1].before(queue[child])) child++
            if (!queue[child].before(last)) break
            queue[i] = queue[child]
            i = child
        }
        queue[i] = last
        return top
    }
}
