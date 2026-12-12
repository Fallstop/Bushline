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
    private val search = SectionSearch(section)
    private var anchor: Pair<PositionFix, ProgressCandidate>? = null
    private var lastFix: PositionFix? = null
    fun resetContinuity() { anchor = null; lastFix = null }

    fun update(fix: PositionFix, now: ClockReading): ProgressResult {
        fixPolicy.reject(fix, now, lastFix)?.let {
            return ProgressResult(ProjectionStatus.REJECTED_FIX, rejection = it)
        }
        lastFix = fix
        val accuracy = fix.horizontalAccuracyMetres!!
        val candidates = search.minima(fix, policy.corridorMetres + accuracy, ::candidate).sortedBy { it.crossTrackMetres }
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
