package nz.bushline.app.shell

import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.app.tracking.FollowText
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Test

class LiveTextTest {
    private val now = ClockReading("b", 100_000_000_000, 1)
    private fun fix(ageSeconds: Long, acc: Double? = 6.0) = PositionFix(-41.0, 173.0, now.copy(elapsedNanos = now.elapsedNanos - ageSeconds * 1_000_000_000), "gps", false, acc)
    private fun live(access: LocationAccess = LocationAccess.PRECISE, source: LocationSourceState = LocationSourceState.REQUESTING,
                     fix: PositionFix? = null, blocked: Boolean = false) =
        LiveUi(LiveLocation(access, source, fix, demands = setOf(LocationDemand.MAP)), now = now, locationBlocked = blocked)

    @Test fun permissionAndProviderStatesAreHonest() {
        assertEquals("off", LiveText.position(LiveUi()).value)
        assertTrue(LiveText.position(live(LocationAccess.NONE, blocked = true)).description.contains("Settings"))
        assertTrue(LiveText.position(live(LocationAccess.APPROXIMATE)).description.contains("needs precise location"))
        assertTrue(LiveText.position(live(source = LocationSourceState.PROVIDER_DISABLED)).description.contains("turned off"))
        assertEquals("…", LiveText.position(live()).value)
    }

    @Test fun freshnessUsesTheReviewedThirtySecondAgeAndUnknownAccuracyIsSaid() {
        assertEquals("±6 m", LiveText.position(live(fix = fix(3))).value)
        assertEquals("±?", LiveText.position(live(fix = fix(3, acc = null))).value)
        val stale = LiveText.position(live(fix = fix(45)))
        assertEquals("old", stale.value)
        assertTrue(stale.alert)
        assertNull("other boot is never fresh", live(fix = fix(3).copy(time = now.copy(bootId = "x"))).ageSeconds(fix(3).copy(time = now.copy(bootId = "x"))))
    }

    @Test fun notificationAndStripShareWordingAndRoundProgress() {
        val def = SectionDefinition("doc:T", "r", "part-1", listOf(TrackVertex(-41.0, 173.0), TrackVertex(-41.0, 173.02)), 0.0, 1600.0)
        val candidate = ProgressCandidate(400.0, 400.0, 1234.0, 2.0, 0, 0.2, -41.0, 173.005, null)
        val ui = RecordingUi("s", "Coast", SessionState.ACTIVE, def, ProjectionStatus.MATCHED, candidate, fix(2))
        assertEquals("Following Coast" to "On the track · 1.20 km left", FollowText.notification(ui, now))
        assertEquals("Recording paused · Coast" to "Paused · last matched 1.20 km left", FollowText.notification(ui.copy(state = SessionState.PAUSED), now))
        assertEquals("Off route", FollowText.state(ui.copy(status = ProjectionStatus.OFF_ROUTE), now))
        assertEquals("Finding your position", FollowText.state(ui.copy(status = null), now))
        assertEquals("No recent position", FollowText.state(ui.copy(lastFix = fix(31)), now))
        assertTrue("strip freshness uses the same rule", !live(fix = fix(31)).isFresh(fix(31)) && live(fix = fix(30)).isFresh(fix(30)))
    }
}
