package nz.bushline.app.tracking

import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationWordsTest {
    private val now = ClockReading("b", 100_000_000_000, 1)
    private val walk = RecordingUi("id", "Walk", SessionState.ACTIVE, null, null, null,
        PositionFix(-41.0, 173.0, now, "gps", false, 5.0), fixCount = 1)
    private val words = NotificationWords()
    private fun say(ui: RecordingUi, screenOn: Boolean) = words.next(ui, now) { screenOn }?.second

    @Test fun theSameWordsAreNotPostedTwice() {
        assertEquals("Recording · 20 m walked", say(walk.copy(walkedMetres = 20.0), true))
        assertNull(say(walk.copy(walkedMetres = 24.0), true))
        assertEquals("Recording · 30 m walked", say(walk.copy(walkedMetres = 31.0), true))
    }

    @Test fun theDistanceWaitsForTheScreen() {
        assertEquals("Recording · 20 m walked", say(walk.copy(walkedMetres = 20.0), true))
        assertNull(say(walk.copy(walkedMetres = 90.0), false))
        assertEquals("Recording · 90 m walked", say(walk.copy(walkedMetres = 90.0), true))
        assertNull(say(walk.copy(walkedMetres = 90.0), true))
    }

    @Test fun aNewStatusIsPostedWithTheScreenOff() {
        assertEquals("Recording · 20 m walked", say(walk.copy(walkedMetres = 20.0), false))
        val lost = walk.copy(walkedMetres = 90.0, lastGap = GapReason.PROVIDER_DISABLED)
        assertEquals("Location off · 90 m walked", say(lost, false))
        assertNull(say(lost, false))
        assertEquals("Recording · 90 m walked", say(walk.copy(walkedMetres = 90.0), false))
        assertEquals("Paused · 90 m walked", say(walk.copy(walkedMetres = 90.0, state = SessionState.PAUSED), false))
    }
}
