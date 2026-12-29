package nz.bushline.shared.elevation

import nz.bushline.shared.elevationpolicy.AlignmentOperation
import nz.bushline.shared.elevationpolicy.NationalDemPolicy
import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.route.ElevationProfile
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * How a route's positions met the DEM: by the identity assumption of [NationalDemPolicy], never a
 * measured datum transformation. It travels with the profile so every label can say so.
 */
data class DemAlignment(
    val source: SourceKind,
    val release: String,
    val indexSha256: String,
    val operation: AlignmentOperation = AlignmentOperation.IDENTITY_DISPLAY_ASSUMPTION,
    val policyId: String = NationalDemPolicy.ID,
    val policyVersion: Int = NationalDemPolicy.VERSION,
)

enum class DatumSummary { NZVD2016, UNVERIFIED, MIXED }

/** A stretch of the line without heights all along it, and why. */
data class ProfileGap(val from: Double, val to: Double, val why: DemGap)

/**
 * Terrain heights along one or more parts of a line. Distances run on across parts, but a part's
 * first sample is never joined to the previous part, so a walk's recording gap stays a gap.
 */
class DemProfile internal constructor(
    private val distance: DoubleArray,
    private val lat: DoubleArray,
    private val lon: DoubleArray,
    /** NaN where there is no height. */
    private val height: FloatArray,
    /**
     * Bit 0: supported from the previous sample. Bit 1: first sample of a part. Bit 2: this sample's
     * tiles are not on this phone. Bit 3: NZVD2016. Bit 4: the interval before it has such tiles.
     * Bit 5: a check inside the interval before it read unverified heights.
     */
    private val flags: ByteArray,
    val spacingMetres: Double,
    val coarsestZoom: Int?,
    val alignment: DemAlignment,
    /** Some finer tiles could not be read and a coarser zoom stood in; worth trying again later. */
    val degraded: Boolean = false,
    /** Cells (`x shl 32 or y` at the cell zoom) whose pixels went into any height, for datum and credit text. */
    val cells: Set<Long> = emptySet(),
) {
    val size: Int get() = distance.size
    val length: Double get() = distance.last()
    fun distanceAt(i: Int) = distance[i]
    fun heightAt(i: Int): Double? = height[i].takeUnless { it.isNaN() }?.toDouble()
    fun supportedFromPrevious(i: Int) = flags[i].toInt() and SUPPORTED != 0
    fun partStart(i: Int) = flags[i].toInt() and PART != 0

    val partStarts: List<Double> = (1 until size).filter(::partStart).map { distance[it] }
    /** The latitude furthest from the equator, where the sampler measured its pixel. */
    val pixelLatitude: Double = lat.maxOf { abs(it) }
    /** A lone height between two gaps is neither drawn nor in the datum totals, so it is not reported either. */
    private fun covered(i: Int) =
        (i > 0 && !partStart(i) && supportedFromPrevious(i)) || (i + 1 < size && !partStart(i + 1) && supportedFromPrevious(i + 1))
    val minMetres: Double?
    val maxMetres: Double?

    val coveredMetres: Double
    val verifiedMetres: Double
    /** Every interval within each part has heights all along it. */
    val complete: Boolean
    /** Climb counted in steps over [ElevationProfile.HYSTERESIS_M] within covered stretches, so DEM texture is not totalled as climb. */
    val ascentMetres: Double
    val descentMetres: Double
    val gaps: List<ProfileGap>

    init {
        var covered = 0.0; var verified = 0.0
        val holes = ArrayList<ProfileGap>()
        for (i in 1 until size) {
            if (partStart(i)) continue
            val d = distance[i] - distance[i - 1]
            if (supportedFromPrevious(i)) {
                covered += d
                if (flags[i].toInt() and VERIFIED != 0 && flags[i - 1].toInt() and VERIFIED != 0 && flags[i].toInt() and INTERVAL_UNVERIFIED == 0) verified += d
            } else {
                val offline = (flags[i].toInt() or flags[i - 1].toInt()) and OFFLINE != 0 || flags[i].toInt() and INTERVAL_OFFLINE != 0
                val why = if (offline) DemGap.NOT_ON_PHONE else DemGap.NO_DATA
                val last = holes.lastOrNull()
                if (last != null && last.to == distance[i - 1] && last.why == why) holes[holes.lastIndex] = last.copy(to = distance[i])
                else holes += ProfileGap(distance[i - 1], distance[i], why)
            }
        }
        coveredMetres = covered; verifiedMetres = verified; gaps = holes
        var lo = Float.NaN; var hi = Float.NaN
        for (i in 0 until size) if (covered(i)) { if (lo.isNaN() || height[i] < lo) lo = height[i]; if (hi.isNaN() || height[i] > hi) hi = height[i] }
        minMetres = lo.takeUnless { it.isNaN() }?.toDouble(); maxMetres = hi.takeUnless { it.isNaN() }?.toDouble()
        complete = (0 until size).all { heightAt(it) != null } && (1 until size).all { partStart(it) || supportedFromPrevious(it) }
        val (up, down) = climb(0.0)
        ascentMetres = up; descentMetres = down
    }

    /**
     * Climb and descent from [from] to the end, over covered stretches only. The steps are those of the whole line,
     * less what has been climbed of the one under way, so this never exceeds the whole and only falls along the line.
     */
    fun climb(from: Double): Pair<Double, Double> {
        var up = 0.0; var down = 0.0
        var ref = Double.NaN; var lowest = 0.0; var highest = 0.0
        for (i in 1 until size) {
            if (partStart(i) || !supportedFromPrevious(i)) { ref = Double.NaN; continue }
            val before = height[i - 1].toDouble(); val h = height[i].toDouble()
            if (ref.isNaN()) { ref = before; lowest = ref; highest = ref }
            if (distance[i - 1] < from) {
                val reached = if (distance[i] <= from) h else before + (h - before) * ((from - distance[i - 1]) / (distance[i] - distance[i - 1]))
                lowest = min(lowest, reached); highest = max(highest, reached)
            }
            if (abs(h - ref) > HYSTERESIS) { if (h > ref) up += h - highest else down += lowest - h; ref = h; lowest = h; highest = h }
        }
        return up to down
    }

    val hasHeights: Boolean get() = minMetres != null
    val missingMetres: Double get() = (length - coveredMetres).coerceAtLeast(0.0)

    val datum: DatumSummary? get() = when {
        coveredMetres <= 0 -> null
        verifiedMetres >= coveredMetres -> DatumSummary.NZVD2016
        verifiedMetres <= 0 -> DatumSummary.UNVERIFIED
        else -> DatumSummary.MIXED
    }

    /** Height at [d], interpolated only across a supported interval. */
    fun elevationAt(d: Double): Double? {
        val i = atJoin(indexAfter(d) ?: return null, d)
        if (distance[i] == d) return heightAt(i)?.takeIf { covered(i) }
        if (!supportedFromPrevious(i)) return null
        val f = (d - distance[i - 1]) / (distance[i] - distance[i - 1])
        return height[i - 1] * (1 - f) + height[i] * f
    }

    /** Where on the line [d] falls; in a part join it is the start of the next part. */
    fun positionAt(d: Double): LatLon? {
        val i = atJoin(indexAfter(d) ?: return null, d)
        if (distance[i] == d || partStart(i)) return LatLon(lat[i], lon[i])
        val f = (d - distance[i - 1]) / (distance[i] - distance[i - 1])
        return LatLon(lat[i - 1] + (lat[i] - lat[i - 1]) * f, lon[i - 1] + (lon[i] - lon[i - 1]) * f)
    }

    /**
     * Covered stretches thinned to about [buckets] points across the whole length, for drawing. A
     * bucket keeps its highest and lowest heights so a summit is not dropped.
     */
    fun runs(buckets: Int): List<List<Pair<Double, Double>>> {
        val width = max(length / buckets.coerceAtLeast(1), 1e-9)
        val out = ArrayList<List<Pair<Double, Double>>>()
        var run = ArrayList<Pair<Double, Double>>()
        var bucket = -1L
        var lo = -1; var hi = -1; var first = -1; var last = -1
        fun flush() {
            if (lo < 0) return
            listOf(lo, hi).filter { it != first && it != last }.distinct().sorted().forEach { run += distance[it] to height[it].toDouble() }
            lo = -1; hi = -1
        }
        fun close() {
            flush()
            // A run always keeps its true ends, so the line meets the gap beside it.
            if (last > first) { run.add(0, distance[first] to height[first].toDouble()); run += distance[last] to height[last].toDouble() }
            if (run.size >= 2) out += run
            run = ArrayList(); bucket = -1; first = -1; last = -1
        }
        for (i in 0 until size) {
            val joined = i > 0 && !partStart(i) && supportedFromPrevious(i)
            if (!joined) close()
            if (height[i].isNaN()) continue
            if (first < 0) first = i
            last = i
            val b = (distance[i] / width).toLong()
            if (b != bucket) { flush(); bucket = b }
            if (lo < 0 || height[i] < height[lo]) lo = i
            if (hi < 0 || height[i] > height[hi]) hi = i
        }
        close()
        return out
    }

    /** At a part join both parts have a sample at [d]; the next part's start is the one meant. */
    private fun atJoin(i: Int, d: Double) = if (i + 1 < size && partStart(i + 1) && distance[i + 1] == d) i + 1 else i

    private fun indexAfter(d: Double): Int? {
        if (!d.isFinite() || d < 0 || d > length) return null
        var lo = 0; var hi = size - 1
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (distance[mid] < d) lo = mid + 1 else hi = mid }
        return lo
    }

    companion object {
        private const val HYSTERESIS = ElevationProfile.HYSTERESIS_M
        internal const val SUPPORTED = 1
        internal const val PART = 2
        internal const val OFFLINE = 4
        internal const val VERIFIED = 8
        internal const val INTERVAL_OFFLINE = 16
        internal const val INTERVAL_UNVERIFIED = 32
    }
}

sealed interface DemProfileResult {
    data class Ready(val profile: DemProfile) : DemProfileResult
    data class Refused(val reason: String) : DemProfileResult
}

object DemProfiles {
    const val MAX_SAMPLES = 100_000
    const val MAX_LENGTH_METRES = 1_000_000.0

    /**
     * Samples each part evenly every pixel of the finest zoom or closer, so no hole wider than a
     * pixel can sit unseen between two samples. A longer line is sampled more sparsely, with each
     * interval still checked pixel by pixel before it counts as covered. [check] is called often, to cancel.
     */
    fun build(
        parts: List<List<LatLon>>, sampler: DemSampler, alignment: DemAlignment, today: PolicyDate, check: () -> Unit = {},
        maxSamples: Int = MAX_SAMPLES,
    ): DemProfileResult {
        refusal(parts, alignment.source, today)?.let { return DemProfileResult.Refused(it) }
        val lines = parts.filter { it.size >= 2 }.map(::LineWalker).filter { it.length > 0 }
        val total = lines.sumOf { it.length }
        if (lines.isEmpty() || total <= 0) return DemProfileResult.Refused("Too short for a profile")
        if (total > MAX_LENGTH_METRES) return DemProfileResult.Refused("Too long for a profile")
        // The pixel is smallest where the line is furthest from the equator.
        val pixel = sampler.pixelMetres(lines.maxOf { it.maxAbsLat })
        val spacing = max(pixel, total / max(1, maxSamples - 2 * lines.size))
        val out = Builder(ceil(total / spacing).toInt() + 2 * lines.size + 1)
        var start = 0.0
        for ((k, line) in lines.withIndex()) {
            val n = max(1, ceil(line.length / spacing).toInt())
            val steps = ceil(line.length / n / pixel).toInt()
            var prev: DemPoint? = null
            for (j in 0..n) {
                val d = if (j == n) line.length else line.length * j / n
                // Interval checks come first: the walker only moves forward.
                var inside: DemPoint = DemPoint.Missing(DemGap.NO_DATA)
                var insideUnverified = false
                if (j > 0 && steps > 1) for (s in 1 until steps) {
                    val at = line.at(line.length * (j - 1 + s.toDouble() / steps) / n)
                    inside = sampler.sample(at.lat, at.lon)
                    if (inside !is DemPoint.Height) break
                    if (inside.datum != HeightDatumStatus.NZVD2016) insideUnverified = true
                }
                val p = line.at(d)
                val point = sampler.sample(p.lat, p.lon)
                val supported = j > 0 && prev is DemPoint.Height && point is DemPoint.Height && (steps <= 1 || inside is DemPoint.Height)
                val offline = (inside as? DemPoint.Missing)?.why == DemGap.NOT_ON_PHONE && steps > 1
                out.add(start + d, p, point, supported, partStart = j == 0 && k > 0, offline, insideUnverified)
                prev = point
                if (j % 256 == 0) check()
            }
            start += line.length
        }
        return DemProfileResult.Ready(out.build(spacing, alignment, sampler.degraded, sampler.contributing.toSet()))
    }

    /** Why [build] would refuse these parts, checked cheaply before any tile is fetched; null when it would not. */
    fun refusal(parts: List<List<LatLon>>, source: SourceKind, today: PolicyDate): String? = when {
        today >= NationalDemPolicy.HORIZON_EXCLUSIVE -> "The height alignment policy has expired"
        source == SourceKind.UNKNOWN -> "Unknown coordinate source"
        parts.size > MAX_SAMPLES / 4 -> "Too many separate parts for a profile"
        parts.sumOf { nz.bushline.shared.geo.Polyline.length(it) } > MAX_LENGTH_METRES -> "Too long for a profile"
        parts.any { p -> p.any { !NationalDemPolicy.contains(it.lat, it.lon) } } -> "Part of this line is outside the area where map heights are reviewed"
        else -> null
    }

    /** Positions by distance along a polyline, for queries that only move forward. */
    private class LineWalker(private val points: List<LatLon>) {
        private val cumulative = DoubleArray(points.size).also { c -> for (i in 1 until points.size) c[i] = c[i - 1] + Geodesy.distance(points[i - 1], points[i]) }
        val length = cumulative.last()
        val maxAbsLat = points.maxOf { abs(it.lat) }
        private var i = 1

        fun at(d: Double): LatLon {
            while (i < points.size - 1 && cumulative[i] < d) i++
            val seg = cumulative[i] - cumulative[i - 1]
            val f = if (seg <= 0) 1.0 else ((d - cumulative[i - 1]) / seg).coerceIn(0.0, 1.0)
            val a = points[i - 1]; val b = points[i]
            return LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
        }
    }

    private class Builder(capacity: Int) {
        val distance = DoubleArray(capacity); val lat = DoubleArray(capacity); val lon = DoubleArray(capacity)
        val height = FloatArray(capacity); val flags = ByteArray(capacity)
        var size = 0; private var coarsest: Int? = null

        fun add(d: Double, p: LatLon, point: DemPoint, supported: Boolean, partStart: Boolean, offlineBefore: Boolean, unverifiedBefore: Boolean) {
            distance[size] = d; lat[size] = p.lat; lon[size] = p.lon
            var f = (if (offlineBefore) DemProfile.INTERVAL_OFFLINE else 0) or (if (unverifiedBefore) DemProfile.INTERVAL_UNVERIFIED else 0)
            if (supported) f = f or DemProfile.SUPPORTED
            if (partStart) f = f or DemProfile.PART
            when (point) {
                is DemPoint.Height -> {
                    height[size] = point.metres.toFloat()
                    if (point.datum == HeightDatumStatus.NZVD2016) f = f or DemProfile.VERIFIED
                    coarsest = minOf(coarsest ?: point.zoom, point.zoom)
                }
                is DemPoint.Missing -> {
                    height[size] = Float.NaN
                    if (point.why == DemGap.NOT_ON_PHONE) f = f or DemProfile.OFFLINE
                }
            }
            flags[size] = f.toByte(); size++
        }

        fun build(spacing: Double, alignment: DemAlignment, degraded: Boolean, cells: Set<Long>) = DemProfile(
            distance.copyOf(size), lat.copyOf(size), lon.copyOf(size), height.copyOf(size), flags.copyOf(size),
            spacing, coarsest, alignment, degraded, cells,
        )
    }
}
