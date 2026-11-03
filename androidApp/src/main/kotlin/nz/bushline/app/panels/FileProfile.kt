package nz.bushline.app.panels

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.route.ElevationProfile

/**
 * Heights an imported file carried, part by part, laid end to end. Totals and the readout use every
 * point; only the drawing is thinned, keeping each bucket's highest and lowest so a summit stays.
 */
class FileProfile private constructor(private val parts: List<Pair<Double, ElevationProfile?>>, val length: Double) {
    val min: Double? = parts.mapNotNull { it.second?.minElevation }.minOrNull()
    val max: Double? = parts.mapNotNull { it.second?.maxElevation }.maxOrNull()
    val ascent: Double = parts.sumOf { it.second?.ascent ?: 0.0 }
    val descent: Double = parts.sumOf { it.second?.descent ?: 0.0 }
    val hasGaps: Boolean = parts.any { it.second == null }

    fun heightAt(d: Double): Double? {
        val (offset, p) = parts.lastOrNull { it.first <= d } ?: return null
        val samples = (p ?: return null).samples
        val local = d - offset
        if (local > p.length) return null
        // Scrubbing asks several times a frame; samples are in distance order.
        val i = samples.binarySearchBy(local) { it.distance }.let { if (it >= 0) it else -it - 1 }.takeIf { it < samples.size } ?: return null
        if (i == 0) return samples[0].elevation
        val a = samples[i - 1]; val b = samples[i]
        return if (b.distance == a.distance) b.elevation else a.elevation + (b.elevation - a.elevation) * (local - a.distance) / (b.distance - a.distance)
    }

    fun series(buckets: Int = 360): ProfileSeries {
        val width = (length / buckets).coerceAtLeast(1e-9)
        val runs = parts.mapNotNull { (offset, p) ->
            p ?: return@mapNotNull null
            val keep = p.samples.indices.groupBy { ((offset + p.samples[it].distance) / width).toLong() }.values.flatMap { idx ->
                listOf(idx.minBy { p.samples[it].elevation }, idx.maxBy { p.samples[it].elevation })
            }.toSortedSet().also { it += 0; it += p.samples.lastIndex }
            keep.map { offset + p.samples[it].distance to p.samples[it].elevation }
        }
        val gaps = parts.indices.filter { parts[it].second == null }.map { k -> parts[k].first..(parts.getOrNull(k + 1)?.first ?: length) }
        return ProfileSeries(length, runs, gaps, parts.drop(1).map { it.first })
    }

    companion object {
        /** Null unless at least one part has a height at every point. */
        fun of(parts: List<List<LatLon>>): FileProfile? {
            var offset = 0.0
            val laid = parts.filter { it.size >= 2 }.map { part ->
                (offset to ElevationProfile.from(part)).also { offset += nz.bushline.shared.geo.Polyline.length(part) }
            }
            return FileProfile(laid, offset).takeIf { laid.any { it.second != null } }
        }
    }
}
