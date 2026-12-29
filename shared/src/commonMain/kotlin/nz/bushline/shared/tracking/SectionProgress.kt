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

/**
 * Owned by one session; only unambiguous accepted matches advance the continuity anchor. For
 * [ProgressPolicy.maxContinuityNanos] a position farther along than can be walked is a jump. After that
 * the line is searched afresh.
 */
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
        val reach = policy.corridorMetres + accuracy
        val last = anchor?.takeIf { (old, _) -> old.time.bootId == fix.time.bootId }
        val elapsed = last?.let { (old, _) -> fix.time.elapsedNanos - old.time.elapsedNanos } ?: 0L
        val lapsed = elapsed > policy.maxContinuityNanos
        // Coming back from the side, the first pass in reach need not be the one walked. See those behind it too.
        val limit = if (lapsed) reach + policy.corridorMetres else reach
        val candidates = search.minima(fix, limit, ::candidate).sortedBy { it.crossTrackMetres }
        val nearby = candidates.filter { it.crossTrackMetres <= reach }
        if (nearby.isEmpty()) return ProgressResult(ProjectionStatus.OFF_ROUTE, candidates = candidates.take(1))
        var plausible = if (last == null) candidates else {
            val (oldFix, oldProgress) = last
            val movement = policy.maxTravelSpeedMetresPerSecond * elapsed / 1e9 +
                accuracy + oldFix.horizontalAccuracyMetres!!
            candidates.filter { abs(it.originalDistanceMetres - oldProgress.originalDistanceMetres) <= movement }
        }
        // A lapsed match can still tell two passes apart, but it cannot rule out all of them.
        if (lapsed && plausible.none { it.crossTrackMetres <= reach }) plausible = candidates
        val best = plausible.firstOrNull() ?: return ProgressResult(ProjectionStatus.DISCONTINUITY, candidates = nearby)
        fun branch(c: ProgressCandidate) = abs(c.originalDistanceMetres - best.originalDistanceMetres) > policy.branchSeparationMetres
        val alternatives = plausible.filter { it.crossTrackMetres <= best.crossTrackMetres + accuracy }
        // Only local minima remain: distant chainages can now represent genuinely different branches.
        if (alternatives.any(::branch)) return ProgressResult(ProjectionStatus.AMBIGUOUS, candidates = alternatives)
        // A wrong pass beside the right one would stay in reach and be matched on and on. Leave that choice to the walker.
        // One ruled out above can still be the right one, reached by a short cut, unless it is clearly the farther.
        if (lapsed && candidates.any { branch(it) &&
                it.crossTrackMetres <= best.crossTrackMetres + if (it in plausible) policy.corridorMetres else accuracy }) {
            return ProgressResult(ProjectionStatus.DISCONTINUITY, candidates = nearby)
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
