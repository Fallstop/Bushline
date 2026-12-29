package nz.bushline.app.tracking

import nz.bushline.shared.format.Units
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.FixPolicy
import nz.bushline.shared.tracking.FixRejection
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.ProjectionStatus
import nz.bushline.shared.tracking.SessionState

enum class FollowTone { GOOD, NEUTRAL, WARN }

/**
 * What the follow strip and the notification may say about the current match. [trusted] is true
 * only for a MATCHED result from a fix that is fresh now, with no gap or rejection since; anything
 * else may show the last matched distance only labelled as such. On a walk with no route there is
 * nothing to match, so [trusted] means only that the position is fresh.
 */
data class FollowStatus(val label: String, val trusted: Boolean, val tone: FollowTone, val away: Double? = null)

/** The one trust rule for following, shared by the in-app strip and the recording notification. */
object FollowStatusRules {
    /** The reviewed fix policy's age limit (30 s), on the boot-elapsed clock. */
    val MAX_FIX_AGE_NANOS: Long = FixPolicy().maxAgeNanos

    /** Null when the age can't be known: no clock reading, or the fix is from another boot. */
    fun ageNanos(fix: PositionFix, now: ClockReading?): Long? =
        now?.takeIf { it.bootId == fix.time.bootId }?.let { (it.elapsedNanos - fix.time.elapsedNanos).coerceAtLeast(0) }

    fun isFresh(fix: PositionFix, now: ClockReading?): Boolean = ageNanos(fix, now)?.let { it <= MAX_FIX_AGE_NANOS } ?: false

    fun of(ui: RecordingUi, now: ClockReading?): FollowStatus {
        val fix = ui.lastFix
        return when {
            ui.problem != null -> FollowStatus("Stopped", false, FollowTone.WARN)
            ui.state == SessionState.STOPPED -> FollowStatus("Ended", false, FollowTone.NEUTRAL)
            ui.state == SessionState.PAUSED -> FollowStatus("Paused", false, FollowTone.NEUTRAL)
            ui.lastGap == GapReason.PROVIDER_DISABLED -> FollowStatus("Location off", false, FollowTone.WARN)
            ui.lastGap == GapReason.PERMISSION_LOST -> FollowStatus("Location not allowed", false, FollowTone.WARN)
            ui.lastGap != null -> FollowStatus("No recent position", false, FollowTone.WARN)
            fix == null || ui.awaitingFix || (ui.following && ui.status == null) -> FollowStatus("Finding your position", false, FollowTone.NEUTRAL)
            ui.rejection != null -> FollowStatus(rejected(ui.rejection), false, FollowTone.WARN)
            !isFresh(fix, now) -> FollowStatus("No recent position", false, FollowTone.WARN)
            !ui.following -> FollowStatus("Recording", true, FollowTone.GOOD)
            ui.status == ProjectionStatus.MATCHED -> matched(ui)
            ui.status == ProjectionStatus.AMBIGUOUS -> FollowStatus("Position ambiguous", false, FollowTone.WARN)
            ui.status == ProjectionStatus.OFF_ROUTE -> FollowStatus("Off route", false, FollowTone.WARN, ui.offRouteMetres)
            ui.status == ProjectionStatus.DISCONTINUITY -> FollowStatus("Finding the track again", false, FollowTone.WARN)
            else -> FollowStatus("Position ignored", false, FollowTone.WARN)
        }
    }

    private fun matched(ui: RecordingUi): FollowStatus {
        val point = ui.lastAccepted
        val route = requireNotNull(ui.section)
        if (point != null) {
            val at = point.originalDistanceMetres
            val marked = route.marks.binarySearch { when {
                it.end < at -> -1
                it.start > at -> 1
                else -> 0
            } }
            val mark = route.marks.getOrNull(marked)
            if (mark?.closed == true) return FollowStatus("Marked closed", true, FollowTone.WARN)
            if (mark?.straight == true) return FollowStatus("Straight line", true, FollowTone.WARN)
            if (point.remainingMetres < 12 && point.crossTrackMetres < 12 && (ui.lastFix?.horizontalAccuracyMetres ?: 99.0) <= 15)
                return FollowStatus("Near finish", true, FollowTone.GOOD)
        }
        val label = when {
            route.routeId.startsWith("route:") -> "On route"
            route.routeId.startsWith("walk:") -> "On saved line"
            else -> "On the track"
        }
        return FollowStatus(label, true, FollowTone.GOOD)
    }

    /**
     * How long until a fresh position classification goes stale with no new fix, so a presenter can
     * refresh once at that moment instead of polling. Null when nothing will change by time alone.
     */
    fun nanosUntilStale(ui: RecordingUi, now: ClockReading?): Long? {
        if (ui.problem != null || ui.state != SessionState.ACTIVE || ui.lastGap != null ||
            ui.rejection != null || ui.awaitingFix || (ui.following && ui.status == null)) return null
        val fix = ui.lastFix ?: return null
        val age = ageNanos(fix, now) ?: return null
        return (MAX_FIX_AGE_NANOS - age + 1).takeIf { it > 0 }
    }

    private fun rejected(r: FixRejection) = when (r) {
        FixRejection.MOCK -> "Mock location ignored"
        FixRejection.POOR_ACCURACY -> "Accuracy too poor"
        FixRejection.MISSING_ACCURACY -> "Accuracy unknown"
        else -> "Position ignored"
    }
}

/** Shared wording so the notification and the in-app strip never disagree. */
object FollowText {
    fun state(ui: RecordingUi, now: ClockReading?): String = FollowStatusRules.of(ui, now).label

    /** Remaining distance, qualified unless it comes from a trusted current match. */
    fun remaining(ui: RecordingUi, status: FollowStatus, distance: (Double) -> String = Units::distance): String? =
        ui.lastAccepted?.let { if (status.trusted) "${distance(it.remainingMetres)} left" else "last matched ${distance(it.remainingMetres)} left" }

    fun notification(ui: RecordingUi, now: ClockReading?): Pair<String, String> {
        val title = when (ui.state) {
            SessionState.PAUSED -> "Recording paused · ${ui.title}"
            SessionState.STOPPED -> "Recording ended · ${ui.title}"
            SessionState.ACTIVE -> if (ui.following) "Following ${ui.title}" else ui.title
        }
        val status = FollowStatusRules.of(ui, now)
        val distance = if (ui.following) remaining(ui, status, ::coarse) else walked(ui, ::coarse)
        return title to listOfNotNull(status.label, status.away?.let { "${coarse(it)} from line" }, distance).joinToString(" · ")
    }

    /**
     * Time since the walk started, pauses included, as the saved walk's duration counts it; null before it has started.
     * One that was cut short stands at its last position until it is carried on.
     */
    fun elapsedMillis(ui: RecordingUi, now: ClockReading?, wallNow: Long): Long? {
        val start = ui.started ?: return null
        val cut = if (ui.recovered) ui.lastFix?.time ?: start else null
        val end = cut ?: now
        val ms = if (end?.bootId == start.bootId) (end.elapsedNanos - start.elapsedNanos) / 1_000_000 else (cut?.wallTimeMillis ?: wallNow) - start.wallTimeMillis
        return ms.coerceAtLeast(0)
    }

    /** Distance walked so far; said once there is any, so a new walk doesn't open with "0 m". */
    fun walked(ui: RecordingUi, distance: (Double) -> String = Units::distance): String? =
        ui.walkedMetres.takeIf { it > 0 }?.let { "${distance(it)} walked" }

    /** Coarse enough that the notification changes every few tens of metres, not every fix. */
    fun coarse(m: Double): String = Units.distance(if (m < 1000) (m / 10).toInt() * 10.0 else (m / 50).toInt() * 50.0)
}
