package nz.bushline.shared.tracking

import nz.bushline.shared.geo.Geodesy
import kotlin.math.abs
import kotlin.math.cos

/**
 * The matcher needs every local minimum in the accuracy corridor, or just the closest
 * one outside it. A box per 64 segments lets a long track reject most of its line in
 * a few hundred comparisons. One neighbouring projection on each side of a box keeps
 * a shared endpoint from becoming a false branch. Owned by a single SectionProgress.
 */
internal class SectionSearch(private val section: TrackSection) {
    private class Block(val first: Int, val last: Int, vertices: Array<TrackVertex>) {
        private var south = 90.0
        private var north = -90.0
        private var west = 180.0
        private var east = -180.0
        private val scale: Double
        var lower = 0.0

        init {
            for (i in first..last + 1) {
                val v = vertices[i]
                south = minOf(south, v.latitude)
                north = maxOf(north, v.latitude)
                west = minOf(west, v.longitude)
                east = maxOf(east, v.longitude)
            }
            // Each segment uses its own origin's latitude. The smallest scale is
            // conservative for all of them, including a clipped start or finish.
            scale = cos(Geodesy.toRadians(maxOf(abs(south), abs(north))))
        }

        fun distanceSquared(fix: PositionFix): Double {
            val dy = maxOf(south - fix.latitude, fix.latitude - north, 0.0)
            val x = fix.longitude
            // A box crossing the date line can still reject by latitude.
            val dx = if (east - west > 180 || x in west..east) 0.0 else {
                val w = abs(west - x)
                val e = abs(east - x)
                minOf(minOf(w,360-w), minOf(e,360-e)) * scale
            }
            return (dx * dx + dy * dy) * METRE_SCALE
        }
    }

    private val vertices = section.vertices
    private val distances = section.distances
    private val blocks = ArrayList<Block>()
    init {
        if (section.lengthMetres > 0.0) {
            var i = 0
            while (i < vertices.lastIndex && distances[i+1] <= section.startMetres) i++
            while (i < vertices.lastIndex && distances[i] < section.endMetres) {
                val first = i
                var last = i
                while (i < vertices.lastIndex && i < first + SIZE && distances[i] < section.endMetres) {
                    if (distances[i+1] > distances[i]) last = i
                    i++
                }
                blocks.add(Block(first, last, vertices))
                while (i < vertices.lastIndex && distances[i+1] == distances[i]) i++
            }
        }
    }

    // Two extra projections are the previous and next non-empty segments.
    private val indices = IntArray(SIZE + 2)
    private val fractions = DoubleArray(SIZE + 2)
    private val along = DoubleArray(SIZE + 2)

    private fun project(fix: PositionFix, i: Int, slot: Int) {
        val start = distances[i]
        val span = distances[i+1] - start
        val low = maxOf(0.0,(section.startMetres - start) / span)
        val high = minOf(1.0,(section.endMetres - start) / span)
        val t = LocalProjection.fraction(vertices[i], vertices[i+1], fix).coerceIn(low,high)
        fractions[slot] = t
        indices[slot] = i
        along[slot] = start + t * span
    }

    private inline fun visit(fix: PositionFix, index: Int, consider: (Int, Double, Double) -> Unit) {
        val block = blocks[index]
        if (index > 0) project(fix, blocks[index-1].last, 0) else along[0] = Double.NaN
        var n = 1
        for (i in block.first..block.last) if (distances[i+1] > distances[i]) project(fix, i, n++)
        if (index < blocks.lastIndex) project(fix, blocks[index+1].first, n) else along[n] = Double.NaN
        for (slot in 1 until n) {
            val i = indices[slot]
            val at = along[slot]
            val start = maxOf(distances[i], section.startMetres)
            val end = minOf(distances[i+1], section.endMetres)
            if (at <= start + EPSILON && along[slot-1] < at - EPSILON) continue
            if (at >= end - EPSILON && along[slot+1] > at + EPSILON) continue
            consider(i, fractions[slot], at)
        }
    }

    fun minima(fix: PositionFix, limit: Double, candidate: (PositionFix, Int, Double, Double) -> ProgressCandidate): List<ProgressCandidate> {
        if (blocks.isEmpty()) {
            val start = section.startMetres
            val i = (distances.indexOfFirst { it >= start } - 1).coerceAtLeast(0)
            val span = if (vertices.size > 1) distances[i+1] - distances[i] else 0.0
            return listOf(candidate(fix, i, if (span > 0.0) (start - distances[i]) / span else 0.0, start))
        }
        val found = mutableListOf<ProgressCandidate>()
        var nearest: ProgressCandidate? = null
        fun scan(index: Int) = visit(fix,index) { i,t,at ->
            val hit = candidate(fix,i,t,at)
            if (hit.crossTrackMetres <= limit) {
                val last = found.lastOrNull()
                if (last != null && abs(at - last.originalDistanceMetres) <= EPSILON) {
                    if (hit.crossTrackMetres < last.crossTrackMetres) found[found.lastIndex] = hit
                } else found += hit
            } else {
                val best = nearest
                if (best == null || hit.crossTrackMetres < best.crossTrackMetres ||
                    hit.crossTrackMetres == best.crossTrackMetres && i < best.segmentIndex) nearest = hit
            }
        }
        val cutoff = squared(limit)
        var next = -1
        for (i in blocks.indices) {
            val block = blocks[i]
            block.lower = block.distanceSquared(fix)
            if (block.lower <= cutoff) scan(i)
            else if (next < 0 || block.lower < blocks[next].lower) next = i
        }
        if (found.isNotEmpty()) return found
        // Off the line. Seed the upper bound with the nearest box, then refine
        // anywhere else that could beat it. Equal distances prefer the first leg.
        fun best() = squared(nearest?.crossTrackMetres ?: Double.POSITIVE_INFINITY)
        if (next >= 0 && blocks[next].lower <= best()) scan(next)
        for (i in blocks.indices) {
            val lower = blocks[i].lower
            if (i != next && lower > cutoff && lower <= best()) scan(i)
        }
        return listOfNotNull(nearest)
    }

    private companion object {
        const val SIZE = 64
        const val EPSILON = 1e-6
        val METRE_SCALE = (Geodesy.toRadians(1.0) * Geodesy.EARTH_RADIUS_M).let { it * it }
        fun squared(m: Double) = (m + EPSILON) * (m + EPSILON)
    }
}
