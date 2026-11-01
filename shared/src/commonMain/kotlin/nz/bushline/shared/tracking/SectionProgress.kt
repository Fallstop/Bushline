package nz.bushline.shared.tracking

import kotlinx.serialization.Serializable
import kotlin.math.*

@Serializable
data class ProgressCandidate(
    val originalDistanceMetres: Double,
    val sectionTravelledMetres: Double,
    val remainingMetres: Double,
    val crossTrackMetres: Double,
    val segmentIndex: Int,
    val segmentFraction: Double,
    val latitude: Double,
    val longitude: Double,
    val profileElevation: Height?,
)

@Serializable
enum class ProjectionStatus { MATCHED, AMBIGUOUS, OFF_ROUTE, DISCONTINUITY, REJECTED_FIX }
data class ProgressResult(
    val status: ProjectionStatus,
    val accepted: ProgressCandidate? = null,
    val candidates: List<ProgressCandidate> = emptyList(),
    val rejection: FixRejection? = null,
)

@Serializable
data class ProgressPolicy(
    val maxTravelSpeedMetresPerSecond: Double = 4.0,
    val corridorMetres: Double = 30.0,
    val branchSeparationMetres: Double = 20.0,
    val maxContinuityNanos: Long = 120_000_000_000,
) {
    init {
        require(listOf(maxTravelSpeedMetresPerSecond, corridorMetres, branchSeparationMetres)
            .all { it.isFinite() && it > 0 } && maxContinuityNanos > 0)
    }
}

/** Owned by one session; only unambiguous accepted matches advance the continuity anchor. */
class SectionProgress(
    private val section: TrackSection,
    private val fixPolicy: FixPolicy = FixPolicy(),
    private val policy: ProgressPolicy = ProgressPolicy(),
) {
    private var anchor: Pair<PositionFix, ProgressCandidate>? = null
    private var lastFix: PositionFix? = null
    fun resetContinuity() { anchor = null; lastFix = null }

    fun update(fix: PositionFix, now: ClockReading): ProgressResult {
        fixPolicy.reject(fix, now, lastFix)?.let {
            return ProgressResult(ProjectionStatus.REJECTED_FIX, rejection = it)
        }
        lastFix = fix
        val accuracy = fix.horizontalAccuracyMetres!!
        val candidates = project(fix).sortedBy { it.crossTrackMetres }
        val nearby = candidates.filter { it.crossTrackMetres <= policy.corridorMetres + accuracy }
        if (nearby.isEmpty()) return ProgressResult(ProjectionStatus.OFF_ROUTE, candidates = candidates.take(1))
        val previous = anchor
        val plausible = if (previous == null) nearby else {
            val (oldFix, oldProgress) = previous
            val delta = fix.time.elapsedNanos - oldFix.time.elapsedNanos
            if (oldFix.time.bootId != fix.time.bootId || delta <= 0 || delta > policy.maxContinuityNanos) {
                return ProgressResult(ProjectionStatus.DISCONTINUITY, candidates = nearby)
            }
            val movement = policy.maxTravelSpeedMetresPerSecond * delta / 1e9 +
                accuracy + oldFix.horizontalAccuracyMetres!!
            nearby.filter { abs(it.originalDistanceMetres - oldProgress.originalDistanceMetres) <= movement }
        }
        if (plausible.isEmpty()) return ProgressResult(ProjectionStatus.DISCONTINUITY, candidates = nearby)
        val best = plausible.first()
        val alternatives = plausible.filter { it.crossTrackMetres <= best.crossTrackMetres + accuracy }
        // Only local minima remain: distant chainages can now represent genuinely different branches.
        if (alternatives.any { abs(it.originalDistanceMetres - best.originalDistanceMetres) > policy.branchSeparationMetres }) {
            return ProgressResult(ProjectionStatus.AMBIGUOUS, candidates = alternatives)
        }
        anchor = fix to best
        return ProgressResult(ProjectionStatus.MATCHED, best, alternatives)
    }

    private fun project(fix: PositionFix): List<ProgressCandidate> {
        val out = mutableListOf<SegmentProjection>()
        val vertices = section.vertices
        if (vertices.size == 1) return listOf(candidate(fix, 0, 0.0, 0.0))
        for (i in 0 until vertices.lastIndex) {
            val start = section.distances[i]
            val end = section.distances[i + 1]
            if (end < section.startMetres || start > section.endMetres) continue
            if (end == start) {
                if (section.lengthMetres == 0.0) return listOf(candidate(fix, i, 0.0, start))
                continue
            }
            val low = ((section.startMetres - start) / (end - start)).coerceIn(0.0, 1.0)
            val high = ((section.endMetres - start) / (end - start)).coerceIn(0.0, 1.0)
            if (low == high) {
                if (section.lengthMetres == 0.0) return listOf(candidate(fix, i, low, section.startMetres))
                continue
            }
            val projection = LocalProjection(vertices[i].point)
            val b = projection.project(vertices[i + 1].point)
            val p = projection.project(fix.point)
            val t = ((p.east * b.east + p.north * b.north) /
                (b.east * b.east + b.north * b.north)).coerceIn(low, high)
            out += SegmentProjection(maxOf(start, section.startMetres), minOf(end, section.endMetres),
                candidate(fix, i, t, start + t * (end - start)))
        }
        val minima = mutableListOf<ProgressCandidate>()
        out.forEachIndexed { index, segment ->
            val current = segment.nearest
            val distance = current.originalDistanceMetres
            val before = out.getOrNull(index - 1)?.nearest
            val after = out.getOrNull(index + 1)?.nearest
            // A clamped endpoint is not a branch if the adjoining segment gets closer elsewhere.
            if (distance <= segment.start + CHAINAGE_EPSILON && before != null &&
                before.originalDistanceMetres < distance - CHAINAGE_EPSILON) return@forEachIndexed
            if (distance >= segment.end - CHAINAGE_EPSILON && after != null &&
                after.originalDistanceMetres > distance + CHAINAGE_EPSILON) return@forEachIndexed
            val last = minima.lastOrNull()
            if (last != null && abs(last.originalDistanceMetres - distance) <= CHAINAGE_EPSILON) {
                if (current.crossTrackMetres < last.crossTrackMetres) minima[minima.lastIndex] = current
            } else minima += current
        }
        return minima
    }

    private data class SegmentProjection(val start: Double, val end: Double, val nearest: ProgressCandidate)

    private companion object { const val CHAINAGE_EPSILON = 1e-6 }

    private fun candidate(fix: PositionFix, i: Int, t: Double, distance: Double): ProgressCandidate {
        val a = section.vertices[i]
        val b = section.vertices[min(i + 1, section.vertices.lastIndex)]
        val projection = LocalProjection(a.point)
        val end = projection.project(b.point)
        val projected = LocalPoint(end.east * t, end.north * t)
        val point = projection.unproject(projected)
        val p = projection.project(fix.point)
        val height = when {
            t == 0.0 -> a.elevation
            t == 1.0 -> b.elevation
            a.elevation != null && b.elevation != null && a.elevation.datum == b.elevation.datum ->
                Height(a.elevation.metres + t * (b.elevation.metres - a.elevation.metres), a.elevation.datum)
            else -> null
        }
        val travelled = section.travelledAt(distance)
        return ProgressCandidate(distance, travelled, section.lengthMetres - travelled,
            hypot(projected.east - p.east, projected.north - p.north), i, t, point.lat, point.lon, height)
    }
}
