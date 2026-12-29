package nz.bushline.app.tracking

import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.HeadingAccuracy
import nz.bushline.shared.tracking.OrientationSnapshot
import nz.bushline.shared.tracking.ScreenRotation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompassHubTest {
    private fun at(seconds: Double, heading: Double, error: Double? = 5.0, accuracy: HeadingAccuracy = HeadingAccuracy.HIGH) =
        OrientationSnapshot(ClockReading("b", (seconds * 1e9).toLong(), 1), heading, 0.0, 0.0, accuracy, error, ScreenRotation.ROTATION_0)
    private val last = at(0.0, 359.9)

    @Test fun aTurnOfADegreeShowsAtOnce() {
        assertFalse(CompassHub.shows(last, at(0.2, 0.8)))
        assertTrue(CompassHub.shows(last, at(0.2, 1.0)))
    }

    @Test fun aSmallTurnShowsWithinTheSecondAndAPhoneLyingStillNever() {
        assertFalse(CompassHub.shows(last, at(0.8, 0.2)))
        assertTrue(CompassHub.shows(last, at(1.0, 0.2)))
        assertFalse(CompassHub.shows(last, at(60.0, 0.0)))
    }

    @Test fun theAccuracyShows() {
        assertTrue(CompassHub.shows(last, at(0.2, 359.9, accuracy = HeadingAccuracy.LOW)))
        assertFalse(CompassHub.shows(last, at(1.0, 359.9, error = 5.3)))
        assertTrue(CompassHub.shows(last, at(1.0, 359.9, error = 9.0)))
    }
}
