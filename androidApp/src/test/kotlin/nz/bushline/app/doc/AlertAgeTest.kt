package nz.bushline.app.doc

import nz.bushline.shared.doc.GuideAlert
import nz.bushline.shared.doc.GuideBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class AlertAgeTest {
    private val now = Instant.parse("2026-11-26T08:00:00Z")
    private fun age(asOf: String?) = AlertAge.of(asOf, now)

    @Test fun freshAlertsAreCurrentWithTheirNewZealandDate() {
        // 06:14 UTC is 19:14 the same day in New Zealand (NZDT, +13).
        assertEquals(AlertsAsOf("26 Nov 2026", AlertFreshness.Current), age("2026-11-26T06:14:47Z")!!.copy(at = null))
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

    @Test fun aDateAloneIsTheStartOfThatDayInNewZealand() {
        // The 2026-11-24 guide: midnight 24 Nov in New Zealand, two and a bit days before [now].
        assertEquals(AlertsAsOf("24 Nov 2026", AlertFreshness.Current), age("2026-11-24")!!.copy(at = null))
        assertEquals(AlertFreshness.Stale, AlertAge.of("2026-11-24", Instant.parse("2026-12-08T12:00:00Z"))!!.freshness)
    }

    @Test fun nothingToGoOnIsNoDate() {
        assertNull(age(null))
        assertNull(age("yesterday"))
    }

    private fun alert(text: String, date: String? = null) =
        GuideAlert(date, "Track closed", listOf(GuideBlock(GuideBlock.Kind.Paragraph, "Closed."), GuideBlock(GuideBlock.Kind.Paragraph, text)))

    @Test fun anAlertDatesFromWhenDocFirstPublishedIt() {
        assertEquals(LocalDate.of(2026, 2, 3), AlertAge.since(alert("First published on 3 February 2026. Last reviewed on 11 November 2026.", "11 November 2026")))
        assertEquals(LocalDate.of(2026, 11, 11), AlertAge.since(alert("Reviewed regularly.", "11 November 2026")))
        assertNull(AlertAge.since(alert("Reviewed regularly.")))
    }

    @Test fun aFewDaysOldTheCheckDateShowsOnlyBesideARecentAlert() {
        val aging = age("2026-11-21T08:00:00Z")
        assertFalse(AlertAge.showChecked(aging, listOf(LocalDate.of(2019, 3, 1))))
        assertTrue(AlertAge.showChecked(aging, listOf(LocalDate.of(2019, 3, 1), LocalDate.of(2026, 11, 10))))
        assertTrue(AlertAge.showChecked(aging, listOf(null)))
        assertFalse(AlertAge.showChecked(age("2026-11-25T08:00:00Z"), listOf(LocalDate.of(2026, 11, 24))))
        assertTrue(AlertAge.showChecked(age("2026-11-01T08:00:00Z"), listOf(LocalDate.of(2019, 3, 1))))
    }

    @Test fun sinceIsTheDayForRecentAlertsAndTheMonthForOldOnes() {
        assertEquals("since 24 Nov", AlertAge.formatSince(LocalDate.of(2026, 11, 24), now))
        assertEquals("since Mar 2019", AlertAge.formatSince(LocalDate.of(2019, 3, 1), now))
    }
}
