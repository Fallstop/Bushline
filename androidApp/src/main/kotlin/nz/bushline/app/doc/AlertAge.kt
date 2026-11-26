package nz.bushline.app.doc

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How far DOC's alerts can be trusted from their age: when they were last checked against DOC (the live
 * copy's `checkedAt`, refreshed daily outside releases; else the release's own time). Old alerts mean the
 * phone has been offline, or the server's refresh has stopped.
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
     * From [asOf]: a UTC ISO time, or a date (YYYY-MM-DD, taken as the start of that day in New Zealand),
     * which guides from before 2026-11-26 are limited to. Null when it is neither.
     */
    fun of(asOf: String?, now: Instant): AlertsAsOf? {
        val at = instant(asOf) ?: return null
        val age = Duration.between(at, now)
        val freshness = when {
            age > Duration.ofDays(STALE_DAYS) -> AlertFreshness.Stale
            age > Duration.ofDays(AGING_DAYS) -> AlertFreshness.Aging
            else -> AlertFreshness.Current
        }
        return AlertsAsOf(DAY.format(at.atZone(NZ)), freshness)
    }

    /** The guide's alerts, live or from its release, as of when they were last checked. */
    fun of(guide: DocGuide, now: Instant = Instant.now()): AlertsAsOf? = of(guide.alertsAsOf, now)

    fun instant(asOf: String?): Instant? = asOf?.let { s ->
        runCatching { Instant.parse(s) }.getOrNull() ?: runCatching { LocalDate.parse(s).atStartOfDay(NZ).toInstant() }.getOrNull()
    }
}
