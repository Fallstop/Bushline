package nz.bushline.app.doc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class AlertAgeTest {
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private fun age(fetchedAt: String?, snapshot: String? = null) = AlertAge.of(fetchedAt, snapshot, now)

    @Test fun freshAlertsAreCurrentWithTheirNewZealandDate() {
        // 06:14 UTC is 19:14 the same day in New Zealand (NZDT, +13).
        assertEquals(AlertsAsOf("26 Nov 2026", AlertFreshness.Current), age("2026-11-26T06:14:47Z"))
        assertEquals(AlertFreshness.Current, age("2026-11-23T08:00:00Z")!!.freshness)
    }

    @Test fun afterThreeDaysTheyMayBeOutOfDate() {
        assertEquals(AlertFreshness.Aging, age("2026-11-23T07:59:59Z")!!.freshness)
        assertEquals(AlertFreshness.Aging, age("2026-11-12T08:00:00Z")!!.freshness)
    }

    @Test fun afterFourteenDaysOnlyTheHeadingsStay() {
        assertEquals(AlertFreshness.Stale, age("2026-11-12T07:59:59Z")!!.freshness)
        assertEquals("1 Oct 2026", age("2026-10-01T00:00:00Z")!!.date)
    }

    @Test fun aGuideWithoutFetchTimesUsesItsSnapshotDate() {
        // The 2026-11-24 guide: midnight 24 Nov in New Zealand, two and a bit days before [now].
        assertEquals(AlertsAsOf("24 Nov 2026", AlertFreshness.Current), age(null, "2026-11-24"))
        assertEquals(AlertFreshness.Stale, AlertAge.of(null, "2026-11-24", Instant.parse("2026-12-08T12:00:00Z"))!!.freshness)
        assertEquals("a fetch time wins over the snapshot", "26 Nov 2026", age("2026-11-26T06:14:47Z", "2026-11-01")!!.date)
    }

    @Test fun nothingToGoOnIsNoDate() {
        assertNull(age(null, null))
        assertNull(age("yesterday", "not a date"))
    }
}
