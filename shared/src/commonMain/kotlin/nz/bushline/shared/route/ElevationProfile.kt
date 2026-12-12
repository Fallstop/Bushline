package nz.bushline.shared.route

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import kotlin.math.abs

data class ProfileSample(val distance: Double, val elevation: Double)

data class ElevationProfile(val samples: List<ProfileSample>, val ascent: Double, val descent: Double) {
    val length: Double get() = samples.lastOrNull()?.distance ?: 0.0
    val minElevation: Double get() = samples.minOf { it.elevation }
    val maxElevation: Double get() = samples.maxOf { it.elevation }

    /** Keeps the first and last samples and evenly strided ones between, for drawing. */
    fun downsample(maxSamples: Int): List<ProfileSample> {
        require(maxSamples >= 2)
        if (samples.size <= maxSamples) return samples
        val step = (samples.size - 1).toDouble() / (maxSamples - 1)
        return List(maxSamples) { index ->
            if (index == maxSamples - 1) samples.last()
            else samples[(index * step).toInt()]
        }
    }

    fun section(fromDistance: Double, toDistance: Double): List<ProfileSample> =
        samples.filter { it.distance in fromDistance..toDistance }

    companion object {
        /** Changes smaller than this are treated as noise when totalling climb. */
        const val HYSTERESIS_M = 4.0

        /** Parts end to end, with nothing counted between them; null unless every part has a profile. */
        fun fromParts(parts: List<List<LatLon>>): ElevationProfile? {
            val each = parts.map { from(it) ?: return null }.ifEmpty { return null }
            var offset = 0.0
            val samples = each.flatMap { p -> p.samples.map { it.copy(distance = it.distance + offset) }.also { offset += p.length } }
            return ElevationProfile(samples, each.sumOf { it.ascent }, each.sumOf { it.descent })
        }

        /** Null when any vertex lacks elevation. Do not count across gaps in the file. */
        fun summary(points: List<LatLon>): ElevationTotals? {
            if (points.size < 2) return null
            var ref = points.first().ele ?: return null
            var low = ref
            var high = ref
            var up = 0.0
            var down = 0.0
            for (i in 1 until points.size) {
                val h = points[i].ele ?: return null
                low = minOf(low, h)
                high = maxOf(high, h)
                val diff = h - ref
                if (abs(diff) > HYSTERESIS_M) {
                    if (diff > 0) up += diff else down -= diff
                    ref = h
                }
            }
            return ElevationTotals(low, high, up, down)
        }

        fun from(points: List<LatLon>): ElevationProfile? {
            val stats = summary(points) ?: return null
            val d = Polyline.cumulative(points)
            val samples = points.mapIndexed { i, p -> ProfileSample(d[i], p.ele!!) }
            return ElevationProfile(samples, stats.ascent, stats.descent)
        }
    }
}

data class ElevationTotals(val min: Double, val max: Double, val ascent: Double, val descent: Double)
