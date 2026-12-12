package nz.bushline.app.tracking

import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Test

/** One trust rule for strip and notification: a current-match claim needs a fresh, gap-free MATCHED fix. */
class FollowStatusTest {
    private val s = 1_000_000_000L
    private val def = SectionDefinition("doc:T", "r", "part-1", listOf(TrackVertex(-41.0, 173.0), TrackVertex(-41.0, 173.02)), 0.0, 1600.0)
    private val matched = ProgressCandidate(400.0, 400.0, 1234.0, 2.0, 0, 0.2, -41.0, 173.005, null)
    private fun at(elapsedSeconds: Long, boot: String = "b") = ClockReading(boot, elapsedSeconds * s, 1)
    private val fix = PositionFix(-41.0, 173.005, at(100), "gps", false, 5.0)
    private val onSection = RecordingUi("id", "Coast", SessionState.ACTIVE, def, ProjectionStatus.MATCHED, matched, fix, fixCount = 3)
    private fun note(ui: RecordingUi, now: ClockReading?) = FollowText.notification(ui, now).second

    @Test fun freshMatchIsTheOnlyTrustedState() {
        val st = FollowStatusRules.of(onSection, at(110))
        assertEquals(FollowStatus("On the track", true, FollowTone.GOOD), st)
        assertEquals("On the track · 1.20 km left", note(onSection, at(110)))
        assertEquals("1.23 km left", FollowText.remaining(onSection, st))
    }

    @Test fun neverDescribeAStraightOrClosedStretchAsBeingOnTheTrack() {
        val section = def.copy(marks = listOf(SectionMark(300.0, 600.0, straight = true, closed = false),
            SectionMark(900.0, 1100.0, straight = false, closed = true)))
        fun status(at: Double) = FollowStatusRules.of(onSection.copy(section = section,
            lastAccepted = matched.copy(originalDistanceMetres = at, remainingMetres = 1600.0 - at)), at(110))
        assertEquals(FollowStatus("Straight line", true, FollowTone.WARN), status(400.0))
        assertEquals(FollowStatus("Marked closed", true, FollowTone.WARN), status(940.0))
        assertEquals(FollowStatus("Near finish", true, FollowTone.GOOD), status(1599.0))
    }

    @Test fun silenceAloneMakesTheMatchStaleAtTheThirtySecondPolicyAge() {
        val edge = ClockReading("b", 100 * s + FollowStatusRules.MAX_FIX_AGE_NANOS, 1)
        assertTrue(FollowStatusRules.of(onSection, edge).trusted)
        val after = edge.copy(elapsedNanos = edge.elapsedNanos + 1)
        assertEquals(FollowStatus("No recent position", false, FollowTone.WARN), FollowStatusRules.of(onSection, after))
        assertEquals("No recent position · last matched 1.20 km left", note(onSection, after))
        // The presenter refreshes exactly once, when the trusted match crosses the edge.
        assertEquals(FollowStatusRules.MAX_FIX_AGE_NANOS - 10 * s + 1, FollowStatusRules.nanosUntilStale(onSection, at(110)))
        assertNull(FollowStatusRules.nanosUntilStale(onSection, after))
    }

    @Test fun gapsOverrideAnEarlierMatchEvenWhileItsFixIsYoung() {
        val now = at(105)
        assertEquals("Location off · last matched 1.20 km left", note(onSection.copy(lastGap = GapReason.PROVIDER_DISABLED), now))
        assertEquals("Location not allowed", FollowStatusRules.of(onSection.copy(lastGap = GapReason.PERMISSION_LOST), now).label)
        assertEquals("No recent position", FollowStatusRules.of(onSection.copy(lastGap = GapReason.LOST_FIX), now).label)
        assertFalse(FollowStatusRules.of(onSection.copy(rejection = FixRejection.MOCK), now).trusted)
        assertEquals("Mock location ignored", FollowStatusRules.of(onSection.copy(rejection = FixRejection.MOCK), now).label)
        assertNull(FollowStatusRules.nanosUntilStale(onSection.copy(lastGap = GapReason.LOST_FIX), now))
    }

    @Test fun unknownAgeIsNeverTrusted() {
        assertEquals("No recent position", FollowStatusRules.of(onSection, null).label)
        assertFalse(FollowStatusRules.of(onSection, at(101, boot = "other")).trusted)
    }

    @Test fun nonMatchedPausedAndResumedStatesQualifyTheLastMatchedDistance() {
        val now = at(110)
        assertEquals("Off route · last matched 1.20 km left", note(onSection.copy(status = ProjectionStatus.OFF_ROUTE), now))
        assertEquals("Position ambiguous · last matched 1.20 km left", note(onSection.copy(status = ProjectionStatus.AMBIGUOUS), now))
        assertEquals("Finding the track again", FollowStatusRules.of(onSection.copy(status = ProjectionStatus.DISCONTINUITY), now).label)
        assertEquals("Recording paused · Coast" to "Paused · last matched 1.20 km left",
            FollowText.notification(onSection.copy(state = SessionState.PAUSED), now))
        // After resume or recovery the store clears the run's status: waiting, with the old match qualified.
        assertEquals("Finding your position · last matched 1.20 km left", note(onSection.copy(status = null), now))
        assertEquals("Finding your position", note(onSection.copy(status = null, lastAccepted = null, lastFix = null), now))
    }

    @Test fun everyFreshProjectionClassificationSchedulesItsExpiry() {
        for ((projection, label) in listOf(
            ProjectionStatus.MATCHED to "On the track",
            ProjectionStatus.OFF_ROUTE to "Off route",
            ProjectionStatus.AMBIGUOUS to "Position ambiguous",
            ProjectionStatus.DISCONTINUITY to "Finding the track again",
            ProjectionStatus.REJECTED_FIX to "Position ignored",
        )) {
            val ui = onSection.copy(status = projection)
            assertEquals(label, FollowStatusRules.of(ui, at(124)).label)
            assertEquals("expiry for $projection", 6 * s + 1, FollowStatusRules.nanosUntilStale(ui, at(124)))
            assertEquals("No recent position · last matched 1.20 km left", note(ui, at(131)))
            assertNull(FollowStatusRules.nanosUntilStale(ui, at(131)))
        }
    }

    @Test fun statesUnaffectedByAgeDoNotScheduleRefreshes() {
        for ((ui, now) in listOf(
            onSection.copy(state = SessionState.PAUSED) to at(124),
            onSection.copy(state = SessionState.STOPPED) to at(124),
            onSection.copy(problem = "write failed") to at(124),
            onSection.copy(lastGap = GapReason.PROVIDER_DISABLED) to at(124),
            onSection.copy(rejection = FixRejection.POOR_ACCURACY) to at(124),
            onSection.copy(status = null) to at(124),
            onSection.copy(lastFix = null) to at(124),
            onSection to null,
            onSection to at(124, "other"),
        )) assertNull(FollowStatusRules.nanosUntilStale(ui, now))
    }
}
