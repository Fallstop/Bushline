package nz.bushline.app.doc

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How far DOC's alerts can be trusted from their age. The server refreshes them daily and republishes at
 * least weekly (docs/doc-guide.md "Refresh"), so alerts much older than a week mean the refresh stopped.
 */
enum class AlertFreshness {
    /** Up to [AlertAge.AGING_DAYS] old: shown as they are, with their date. */
    Current,
    /** Older: still shown, but said to be possibly out of date. */
    Aging,
    /** Older than [AlertAge.STALE_DAYS]: only the headings, and the reader is sent to DOC. */
    Stale,
}

/** When alerts were last fetched, as a reader sees it ("26 Nov 2026"), and how much to trust them. */
data class AlertsAsOf(val date: String, val freshness: AlertFreshness)

object AlertAge {
    const val AGING_DAYS = 3L
    const val STALE_DAYS = 14L
    private val NZ: ZoneId = ZoneId.of("Pacific/Auckland")
    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    /**
     * From the alert list's [fetchedAt] (UTC ISO), else the guide's [snapshotDate] (YYYY-MM-DD, taken as the
     * start of that day in New Zealand), which guides from before 2026-11-26 are limited to. Null with neither.
     */
    fun of(fetchedAt: String?, snapshotDate: String?, now: Instant): AlertsAsOf? {
        val at = fetchedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
            ?: snapshotDate?.let { runCatching { LocalDate.parse(it).atStartOfDay(NZ).toInstant() }.getOrNull() }
            ?: return null
        val age = Duration.between(at, now)
        val freshness = when {
            age > Duration.ofDays(STALE_DAYS) -> AlertFreshness.Stale
            age > Duration.ofDays(AGING_DAYS) -> AlertFreshness.Aging
            else -> AlertFreshness.Current
        }
        return AlertsAsOf(DAY.format(at.atZone(NZ)), freshness)
    }

    /** A place's alerts: its own fetch time, else the guide's newest, else the guide's snapshot date. */
    fun of(guide: DocGuide, id: String, now: Instant = Instant.now()): AlertsAsOf? =
        of(guide.alerts(id)?.fetchedAt ?: guide.alertsFetchedAt, guide.snapshotDate, now)
}
