package nz.bushline.app.watch

import nz.bushline.shared.watch.WatchLine
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Words for the watch, in the letters its fonts have: the twin of pebble/common/phone/plain.ts and pebble/app/phone/words.ts. */
internal object WatchWords {
    private val UNKNOWN = Regex("""[^ -~\s°·±½¼¾’āēīōūĀĒĪŌŪéèüöäëïñçÉôâ]""")
    private val DASHES = Regex("[\u2010-\u2015\u2190-\u2194\u2212]")
    private val SPACES = Regex("""\s+""")
    private val LIKE = mapOf("ß" to "ss", "æ" to "ae", "Æ" to "Ae", "ø" to "o", "Ø" to "O", "ł" to "l", "Ł" to "L")
    private const val NAME = 40

    /** The same words, without what the watch would draw as nothing. */
    fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC).replace(DASHES, "-")
        .replace('‘', '’').replace(Regex("[“”]"), "\"").replace("…", "...")
        .replace(UNKNOWN) { LIKE[it.value] ?: Normalizer.normalize(it.value, Normalizer.Form.NFD).take(1) }
        .replace(UNKNOWN, " ").replace(SPACES, " ").trim()

    /** The name of a route. */
    fun name(title: String): String = WatchLine.shorten(plain(title), NAME).ifEmpty { "Route" }

    fun distance(metres: Double): String {
        val m = Math.round(metres)
        // As JavaScript rounds: from the number itself, not from its shortest digits.
        fun km(digits: Int) = BigDecimal(m / 1000.0).setScale(digits, RoundingMode.HALF_UP).toPlainString() + " km"
        return if (m < 1000) "$m m" else if (m < 10_000) km(2) else km(if (m < 99_950) 1 else 0)
    }

    /** As a track sign would: "10 min", "45 min", "7½ h", "24 h". */
    fun walk(minutes: Double): String {
        val quarters = Math.round(minutes / 15)
        val fives = maxOf(1, Math.round(minutes / 5))
        return when {
            quarters >= 40 -> "${Math.round(minutes / 60)} h"
            fives < 6 -> "${fives * 5} min"
            quarters < 4 -> "${quarters * 15} min"
            else -> "${quarters / 4}${listOf("", "¼", "½", "¾")[(quarters % 4).toInt()]} h"
        }
    }

    fun elapsed(seconds: Long): String {
        val minutes = seconds / 60
        return if (minutes < 1) "$seconds s" else if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** "Sat 27 Dec", as pebble/app/phone/walkName.ts names a day. */
    fun day(millis: Long, zone: ZoneId): String = DAY.format(Instant.ofEpochMilli(millis).atZone(zone))
    fun time(millis: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(millis).atZone(zone))
}
