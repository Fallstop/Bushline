package nz.bushline.shared.plan

import nz.bushline.shared.route.WalkingTime
import kotlin.test.Test
import kotlin.test.assertEquals

class WalkingTimeTest {
    @Test fun flatWalkIsFourKilometresAnHour() {
        assertEquals(2.0, WalkingTime.hours(8_000.0, 0.0, 0.0), 1e-9)
    }

    @Test fun climbAndDescentAddUpAsVerticalTime() {
        // 600 m up is 2 h, 500 m down is 1 h: 3 h vertical against 1 h flat, so 3 + 1/2.
        assertEquals(3.5, WalkingTime.hours(4_000.0, 600.0, 500.0), 1e-9)
    }

    @Test fun theSmallerTimeCountsByHalf() {
        // 12 km flat is 3 h; 300 m up is 1 h: 3 + 0.5.
        assertEquals(3.5, WalkingTime.hours(12_000.0, 300.0, 0.0), 1e-9)
    }

    @Test fun routeburnSampleIsAboutSevenAndAHalfHours() {
        val h = WalkingTime.hours(18_800.0, 1_106.0, 695.0)
        assertEquals(7.43, h, 0.01)
        assertEquals("about 7½ h", WalkingTime.label(h))
    }

    @Test fun roundsToTheNearestQuarterHour() {
        assertEquals("about 2 h", WalkingTime.label(2.1))
        assertEquals("about 2¼ h", WalkingTime.label(2.13))
        assertEquals("about 2¾ h", WalkingTime.label(2.8))
        assertEquals("about 3 h", WalkingTime.label(2.9))
        assertEquals("about 1 h", WalkingTime.label(1.0))
    }

    @Test fun underAnHourIsSaidInMinutes() {
        assertEquals("about 45 min", WalkingTime.label(0.8))
        assertEquals("about 30 min", WalkingTime.label(0.5))
        assertEquals("about 15 min", WalkingTime.label(0.01))
    }

    @Test fun negativeInputsCountAsNothing() {
        assertEquals(0.0, WalkingTime.hours(-5.0, -1.0, -1.0), 1e-9)
    }
}
