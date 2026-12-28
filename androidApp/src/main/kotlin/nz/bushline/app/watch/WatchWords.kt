package nz.bushline.app.watch

import nz.bushline.shared.watch.WatchLine
import java.text.Normalizer

/** Words for the watch, in the letters its fonts have: the twin of pebble/common/phone/plain.ts. */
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
}
