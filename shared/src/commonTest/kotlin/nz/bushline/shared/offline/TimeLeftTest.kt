package nz.bushline.shared.offline

import kotlin.test.*

class TimeLeftTest {
    private val s = 1_000_000_000L

    @Test fun silentUntilMeasuredThenSteady() {
        val t = TimeLeft()
        val total = 100_000_000L
        val shown = (0..40).map { i -> i to t.sample(i * s, i * 1_000_000L, total) }
        assertTrue(shown.filter { it.first < 12 }.all { it.second == null }, "nothing before twelve seconds of progress")
        val first = shown.first { it.second != null }
        assertTrue(first.first in 12..22, "steady within a few seconds of measuring: ${first.first}")
        // 1 MB/s with 60 MB left at 40 s.
        assertEquals(60L, shown.last().second)
    }

    @Test fun aChangingRateGoesQuietUntilItSettles() {
        val t = TimeLeft()
        var done = 0L
        val shown = (0..40).map { i ->
            done += if (i < 25) 2_000_000L else 200_000L
            i to t.sample(i * s, done, 400_000_000L)
        }
        assertNotNull(shown[24].second, "steady at 2 MB/s")
        assertTrue(shown.filter { it.first in 31..40 }.all { it.second == null }, "a tenfold slowdown is not steady: $shown")
    }

    @Test fun steppingBackStartsAgain() {
        val t = TimeLeft()
        repeat(30) { t.sample(it * s, it * 1_000_000L, 100_000_000L) }
        assertNotNull(t.sample(30 * s, 30_000_000L, 100_000_000L))
        assertNull(t.sample(31 * s, 20_000_000L, 100_000_000L), "progress after a crash restarts the measurement")
    }

    @Test fun textRoundsUp() {
        assertEquals("10 s left", TimeLeft.text(0))
        assertEquals("40 s left", TimeLeft.text(31))
        assertEquals("1 min left", TimeLeft.text(60))
        assertEquals("2 min left", TimeLeft.text(61))
        assertEquals("1 h left", TimeLeft.text(3600))
        assertEquals("1 h 5 min left", TimeLeft.text(3601))
        assertEquals("12 h left", TimeLeft.text(11 * 3600 + 1))
    }
}
