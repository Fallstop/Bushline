package nz.bushline.shared.elevation

import kotlin.math.*

data class ProfileSampling(val spacingMetres: Double = 20.0, val maxSamples: Int = 20_000) {
    init {
        require(spacingMetres.isFinite() && spacingMetres > 0)
        require(maxSamples in 2..20_000)
    }
}

data class TerrainProfileSample(
    val distanceMetres: Double,
    val position: Nzgd2000Position,
    val elevationMetres: Double?,
    /** Entire preceding straight interval has grid support; false at the first sample. */
    val supportedFromPrevious: Boolean,
)

data class ProfileCoverage(
    val validSamples: Int,
    val totalSamples: Int,
    val supportedDistanceMetres: Double,
    val totalDistanceMetres: Double,
    val complete: Boolean,
) {
    val distanceFraction: Double? get() =
        if (totalDistanceMetres == 0.0) null else supportedDistanceMetres / totalDistanceMetres
}

sealed interface ProfileClimb {
    /** Sample-resolution estimates, not physical climb or survey accuracy. No smoothing/hysteresis. */
    data class Complete(val ascentMetres: Double, val descentMetres: Double) : ProfileClimb
    /** Only adjacent supported intervals contribute. Never a full-route ascent/descent. */
    data class Partial(val observedAscentMetres: Double, val observedDescentMetres: Double) : ProfileClimb
}

class TerrainProfile internal constructor(
    samples: List<TerrainProfileSample>,
    val gridSpec: ElevationGridSpec,
    val provenance: ElevationProvenance,
    val sampling: ProfileSampling,
) {
    private val values = samples.toTypedArray()
    val samples: List<TerrainProfileSample> get() = values.toList()
    val lengthMetres: Double = values.last().distanceMetres
    val coverage: ProfileCoverage
    val climb: ProfileClimb
    val minElevationMetres: Double? = values.mapNotNull { it.elevationMetres }.minOrNull()
    val maxElevationMetres: Double? = values.mapNotNull { it.elevationMetres }.maxOrNull()

    init {
        var supported = 0.0
        var up = 0.0
        var down = 0.0
        var complete = values.all { it.elevationMetres != null }
        for (i in 1 until values.size) {
            val a = values[i - 1]
            val b = values[i]
            if (!b.supportedFromPrevious) { complete = false; continue }
            supported += b.distanceMetres - a.distanceMetres
            val delta = b.elevationMetres!! - a.elevationMetres!!
            up += maxOf(0.0, delta)
            down += maxOf(0.0, -delta)
        }
        coverage = ProfileCoverage(values.count { it.elevationMetres != null }, values.size,
            supported, lengthMetres, complete)
        climb = if (complete) ProfileClimb.Complete(up, down) else ProfileClimb.Partial(up, down)
    }

    /** Linear height interpolation by chainage, only across certified supported intervals. */
    fun elevationAt(distanceMetres: Double): Double? {
        if (!distanceMetres.isFinite() || distanceMetres !in 0.0..lengthMetres) return null
        var low = 0
        var high = values.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val sample = values[mid]
            when {
                distanceMetres == sample.distanceMetres -> return sample.elevationMetres
                distanceMetres < sample.distanceMetres -> high = mid - 1
                else -> low = mid + 1
            }
        }
        val a = values[high]
        val b = values[low]
        if (!b.supportedFromPrevious) return null
        val fraction = (distanceMetres - a.distanceMetres) / (b.distanceMetres - a.distanceMetres)
        return a.elevationMetres!! * (1 - fraction) + b.elevationMetres!! * fraction
    }
}

/** One continuous NZGD2000 route part; multipart routes must be generated separately. */
object TerrainProfiles {
    const val MAX_VERTICES = 10_000
    const val MAX_COVERAGE_CHECKS = 200_000

    fun generate(
        grid: ElevationGrid,
        vertices: List<Nzgd2000Position>,
        sampling: ProfileSampling = ProfileSampling(),
    ): TerrainProfile {
        require(vertices.size in 1..MAX_VERTICES)
        require(vertices.all { abs(it.latitude) < 85 }) { "Polar routes unsupported" }
        val lengths = DoubleArray(vertices.size - 1)
        val divisions = IntArray(lengths.size)
        var count = 1L
        var total = 0.0
        for (i in lengths.indices) {
            require(abs(vertices[i + 1].longitude - vertices[i].longitude) < 180) { "Dateline crossing unsupported" }
            val length = distance(vertices[i], vertices[i + 1])
            require(length <= 20_000) { "Densify segments longer than 20 km" }
            lengths[i] = length
            total += length
            require(total <= 500_000) { "Route length cap exceeded" }
            val n = if (length == 0.0) 0.0 else ceil(length / sampling.spacingMetres)
            require(n.isFinite() && n <= sampling.maxSamples - count) { "Profile sample cap exceeded" }
            divisions[i] = n.toInt()
            count += divisions[i]
        }
        val samples = ArrayList<TerrainProfileSample>(count.toInt())
        val first = vertices.first()
        samples += TerrainProfileSample(0.0, first, grid.sample(first), false)
        val budget = CoverageBudget(MAX_COVERAGE_CHECKS)
        var startDistance = 0.0
        for (i in lengths.indices) {
            val a = vertices[i]
            val b = vertices[i + 1]
            val n = divisions[i]
            for (j in 1..n) {
                val fraction = j.toDouble() / n
                val p = if (j == n) b else Nzgd2000Position(
                    a.longitude + (b.longitude - a.longitude) * fraction,
                    a.latitude + (b.latitude - a.latitude) * fraction,
                )
                val distance = startDistance + lengths[i] * fraction
                require(distance > samples.last().distanceMetres) { "Chainage precision exhausted" }
                val supported = grid.supportsSegment(samples.last().position, p, budget)
                samples += TerrainProfileSample(distance, p, grid.sample(p), supported)
            }
            startDistance += lengths[i]
        }
        return TerrainProfile(samples, grid.spec, grid.provenance, sampling)
    }

    /** Spherical chainage on NZGD2000 angles; does not transform them to WGS84. */
    private fun distance(a: Nzgd2000Position, b: Nzgd2000Position): Double {
        val radians = PI / 180
        val dLat = (b.latitude - a.latitude) * radians
        val dLon = (b.longitude - a.longitude) * radians
        val h = sin(dLat / 2).pow(2) + cos(a.latitude * radians) * cos(b.latitude * radians) * sin(dLon / 2).pow(2)
        return 2 * 6_371_008.8 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
