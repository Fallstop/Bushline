package nz.bushline.app.panels

import nz.bushline.shared.format.Units
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.gpx.LeftOut
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The words on the import page, kept apart from layout so they can be tested. */
object ImportText {
    fun summary(s: ImportDraft.Summary): String = listOfNotNull(
        count(s.tracks, "track"), count(s.routes, "route"), count(s.places, "place"),
        Units.distance(s.length).takeIf { s.lines > 0 },
    ).joinToString(" · ").ifEmpty { "Nothing chosen yet" }

    fun heights(h: ImportDraft.Heights?): String = when {
        h == null -> "Not in the file"
        h.known == h.of -> "${range(h)}, from the file"
        else -> "${range(h)}, for ${Units.number(h.known.toDouble())} of ${Units.number(h.of.toDouble())} points"
    }

    /** "Sat 3 Jan, 07:45–11:31 · 3 h 46 min", with the year when it isn't this one. */
    fun recorded(start: Long, end: Long, zone: ZoneId = ZoneId.systemDefault(), now: Long = System.currentTimeMillis()): String {
        val a = Instant.ofEpochMilli(start).atZone(zone)
        val b = Instant.ofEpochMilli(end).atZone(zone)
        val thisYear = Instant.ofEpochMilli(now).atZone(zone).year
        val day = DateTimeFormatter.ofPattern(if (a.year == thisYear && b.year == thisYear) "EEE d MMM" else "EEE d MMM yyyy")
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val span = if (a.toLocalDate() == b.toLocalDate()) "${day.format(a)}, ${clock.format(a)}–${clock.format(b)}"
        else "${day.format(a)} ${clock.format(a)} – ${day.format(b)} ${clock.format(b)}"
        return if (end > start) "$span · ${Formats.duration(end - start)}" else span
    }

    fun leftOut(l: LeftOut): String = listOfNotNull(
        count(l.badCoordinates, "point")?.let { "$it without usable coordinates" },
        count(l.zeroZero, "point")?.let { "$it at 0°, 0° (no GPS fix)" },
        count(l.shortSegments, "segment")?.let { "$it with fewer than two points" },
        count(l.emptyLines, "track or route", "tracks or routes")?.let { "$it with no line" },
    ).joinToString("; ")

    private fun range(h: ImportDraft.Heights) = if (h.min == h.max) "${Units.number(h.min)} m" else "${Units.number(h.min)}–${Units.number(h.max)} m"

    private fun count(n: Int, one: String, many: String = one + "s") = when (n) { 0 -> null; 1 -> "1 $one"; else -> "${Units.number(n.toDouble())} $many" }
}
