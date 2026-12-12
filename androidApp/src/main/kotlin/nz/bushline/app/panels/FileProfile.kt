package nz.bushline.app.panels

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.route.ElevationProfile
import nz.bushline.shared.route.ElevationTotals

/**
 * The file already holds a height at each point. Add just one primitive distance column.
 * Use the same two binary searches for the chart readout and the marker on the map.
 */
class FileProfile private constructor(private val parts: List<Part>, val length: Double) {
    private class Part(val start: Double, val line: List<LatLon>, val heights: ElevationTotals?) {
        val metres = Polyline.cumulative(line)
        val end get() = start + metres.last()
    }

    val min = parts.minOf { it.heights?.min ?: Double.POSITIVE_INFINITY }
    val max = parts.maxOf { it.heights?.max ?: Double.NEGATIVE_INFINITY }
    val ascent = parts.sumOf { it.heights?.ascent ?: 0.0 }
    val descent = parts.sumOf { it.heights?.descent ?: 0.0 }
    val hasGaps = parts.any { it.heights == null }
    private val chart = ProfileSeries(
        length, parts.filter { it.heights != null }.map(::outline),
        parts.filter { it.heights == null }.map { it.start..it.end },
        parts.drop(1).map { it.start },
    )

    fun series() = chart

    private inline fun <T> sample(d: Double, get: (Part, Int, Double) -> T): T? {
        if (d !in 0.0..length) return null
        // At the join between two pieces the next piece owns the marker. Zero length
        // pieces can share an offset, so take the last offset no greater than d.
        var lo = 0
        var hi = parts.size
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (parts[mid].start <= d) lo = mid else hi = mid
        }
        val part = parts[lo]
        val local = (d - part.start).coerceIn(0.0, part.metres.last())
        if (local == 0.0) return get(part, 0, 0.0)
        val found = part.metres.binarySearch(local)
        if (found >= 0) return get(part, found, 0.0)
        val i = -found - 2
        return get(part, i, (local - part.metres[i]) / (part.metres[i + 1] - part.metres[i]))
    }

    fun heightAt(d: Double): Double? = sample(d) { part, i, t ->
        if (part.heights == null) null else {
            val start = part.line[i].ele!!
            if (t == 0.0) start else start + (part.line[i + 1].ele!! - start) * t
        }
    }

    fun positionAt(d: Double): LatLon? = sample(d) { part, i, t ->
        if (t == 0.0) part.line[i] else Geodesy.interpolate(part.line[i], part.line[i + 1], t)
    }

    /** Keep both extremes in source order in each bucket, including one-point summits. */
    private fun outline(part: Part): List<Pair<Double, Double>> = buildList {
        val width = (length / 360).coerceAtLeast(1e-9)
        var previous = -1
        fun emit(i: Int) {
            if (i > previous) add(part.start + part.metres[i] to part.line[i].ele!!)
            previous = i
        }
        emit(0)
        var i = 0
        while (i < part.line.size) {
            var low = i
            var high = i
            val bucket = ((part.start + part.metres[i]) / width).toInt()
            i++
            while (i < part.line.size && ((part.start + part.metres[i]) / width).toInt() == bucket) {
                val h = part.line[i].ele!!
                if (h < part.line[low].ele!!) low = i
                if (h > part.line[high].ele!!) high = i
                i++
            }
            emit(minOf(low, high))
            emit(maxOf(low, high))
        }
        emit(part.line.lastIndex)
    }

    companion object {
        /** Skip the distance columns entirely for routes without a complete height run. */
        fun of(parts: List<List<LatLon>>): FileProfile? {
            val heights = parts.map { ElevationProfile.summary(it) }
            if (heights.all { it == null }) return null
            var offset = 0.0
            val laid = parts.mapIndexedNotNull { i, line ->
                if (line.size < 2) null else Part(offset, line, heights[i]).also { offset = it.end }
            }
            return FileProfile(laid, offset)
        }
    }
}
