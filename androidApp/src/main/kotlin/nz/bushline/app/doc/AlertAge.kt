package nz.bushline.app.doc

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import nz.bushline.shared.doc.GuideAlert

/**
 * How far DOC's alerts can be trusted from their age: when they were last checked against DOC (the live
 * copy's `checkedAt`, refreshed daily outside releases; else the release's own time). Old alerts mean the
 * phone has been offline, or the server's refresh has stopped.
 */
enum class AlertFreshness {
    /** Up to [AlertAge.AGING_DAYS] old: the check date shows only with the alerts opened. */
    Current,
    /** Older: the check date also shows closed when an alert is recent enough to have changed ([AlertAge.showChecked]). */
    Aging,
    /** Older than [AlertAge.STALE_DAYS]: the check date always shows. */
    Stale,
}

/** When alerts were last fetched, as a reader sees it ("26 Nov 2026"), and how much to trust them. */
data class AlertsAsOf(val date: String, val freshness: AlertFreshness, val at: Instant? = null)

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
        return AlertsAsOf(DAY.format(at.atZone(NZ)), freshness, at)
    }

    /** The guide's alerts, live or from its release, as of when they were last checked. */
    fun of(guide: DocGuide, now: Instant = Instant.now()): AlertsAsOf? = of(guide.alertsAsOf, now)

    fun instant(asOf: String?): Instant? = asOf?.let { s ->
        runCatching { Instant.parse(s) }.getOrNull() ?: runCatching { LocalDate.parse(s).atStartOfDay(NZ).toInstant() }.getOrNull()
    }

    /** An alert this much younger than the copy may well have changed since; older ones rarely do. */
    const val NEW_ALERT_DAYS = 30L
    private val DOC_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
    private val FIRST_PUBLISHED = Regex("""First published on (\d{1,2} [A-Za-z]+ \d{4})""")
    private val SINCE_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val SINCE_MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

    /** "3 February 2026" as that day, or null. */
    fun docDate(s: String?): LocalDate? = s?.trim()?.let { runCatching { LocalDate.parse(it, DOC_DATE) }.getOrNull() }

    /** When DOC first posted [alert] (its text ends "First published on 3 February 2026. …"), else when it was last reviewed. */
    fun since(alert: GuideAlert): LocalDate? =
        alert.blocks.firstNotNullOfOrNull { FIRST_PUBLISHED.find(it.text)?.groupValues?.get(1) }?.let(::docDate) ?: docDate(alert.date)

    /** Whether a place shows when its alerts were checked without being opened: a few days old matters only for recent alerts. */
    fun showChecked(asOf: AlertsAsOf?, since: List<LocalDate?>): Boolean = when (asOf?.freshness) {
        null, AlertFreshness.Current -> false
        AlertFreshness.Stale -> true
        AlertFreshness.Aging -> {
            val checked = asOf.at?.atZone(NZ)?.toLocalDate()
            checked == null || since.any { it == null || it.plusDays(NEW_ALERT_DAYS).isAfter(checked) }
        }
    }

    /** "since 24 Nov" for the last two months, else "since Mar 2019". */
    fun formatSince(d: LocalDate, now: Instant = Instant.now()): String =
        "since " + (if (d.plusDays(60).isAfter(now.atZone(NZ).toLocalDate())) SINCE_DAY else SINCE_MONTH).format(d)
}
