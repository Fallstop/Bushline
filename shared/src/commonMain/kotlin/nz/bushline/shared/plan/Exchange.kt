package nz.bushline.shared.plan

import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import kotlin.math.abs
import kotlin.math.roundToLong

/** Getting points and lines in and out of Bushline in forms other tools read. */
object Exchange {
    /** Plain text that reads well in a message and still carries both NZ grid and lat/lon. */
    fun placeText(name: String, p: LatLon): String {
        val g = Nztm.forward(p)
        return listOf(
            name,
            coordinates(p),
            "NZTM E ${g.easting.roundToLong()} N ${g.northing.roundToLong()}",
            "https://www.openstreetmap.org/?mlat=${fmt(p.lat)}&mlon=${fmt(p.lon)}#map=16/${fmt(p.lat)}/${fmt(p.lon)}",
        ).joinToString("\n")
    }

    fun coordinates(p: LatLon) = "${fmt(p.lat)}, ${fmt(p.lon)}"

    /** geo: URI so other map apps can open the point directly. */
    fun geoUri(name: String, p: LatLon) = "geo:${fmt(p.lat)},${fmt(p.lon)}?q=${fmt(p.lat)},${fmt(p.lon)}(${name.replace(Regex("[()\\n]"), " ")})"

    fun routeGpx(r: SavedRoute): String = gpx(r.name) {
        r.waypoints.forEachIndexed { i, w -> append(wpt(w.latLon, "${i + 1}")) }
        append("<trk><name>${esc(r.name)}</name><trkseg>")
        r.line.forEach { append("<trkpt lat=\"${fmt(it.lat)}\" lon=\"${fmt(it.lon)}\"/>") }
        append("</trkseg></trk>")
    }

    /** Each run is its own segment, so a gap in the recording stays a gap in the file. */
    fun recordingGpx(r: RecordingSummary): String = gpx(r.title) {
        append("<trk><name>${esc(r.title)}</name>")
        r.runs.filter { it.isNotEmpty() }.forEach { run ->
            append("<trkseg>")
            run.forEach { p -> append("<trkpt lat=\"${fmt(p.at.lat)}\" lon=\"${fmt(p.at.lon)}\"><time>${iso(p.wallMillis)}</time></trkpt>") }
            append("</trkseg>")
        }
        append("</trk>")
    }

    fun placeGpx(name: String, p: LatLon): String = gpx(name) { append(wpt(p, name)) }

    /**
     * Reads what people paste: "-41.29, 174.78", "41.29 S 174.78 E", or an NZTM pair such as
     * "E 1604586 N 5465072" / "1604586 5465072". Returns null for anything else.
     */
    fun parse(text: String): LatLon? {
        val t = text.trim().uppercase()
        val nums = Regex("""-?\d+(?:\.\d+)?""").findAll(t).map { it.value.toDouble() }.toList()
        if (nums.size != 2) return null
        val (a, b) = nums
        // Grid pairs at the edge of these ranges can invert to an impossible longitude; that's no match.
        if (abs(a) in 1_000_000.0..2_200_000.0 && abs(b) in 4_700_000.0..6_300_000.0) return runCatching { Nztm.inverse(NztmPoint(a, b)) }.getOrNull()
        if (abs(b) in 1_000_000.0..2_200_000.0 && abs(a) in 4_700_000.0..6_300_000.0) return runCatching { Nztm.inverse(NztmPoint(b, a)) }.getOrNull()
        val lat = if ('S' in t && a > 0) -a else a
        val lon = if ('W' in t && b > 0) -b else b
        return if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) LatLon(lat, lon) else null
    }

    private inline fun gpx(name: String, body: StringBuilder.() -> Unit) = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<gpx version="1.1" creator="Bushline" xmlns="http://www.topografix.com/GPX/1/1">""")
        append("<metadata><name>${esc(name)}</name></metadata>")
        body()
        append("</gpx>\n")
    }

    private fun wpt(p: LatLon, name: String) = "<wpt lat=\"${fmt(p.lat)}\" lon=\"${fmt(p.lon)}\"><name>${esc(name)}</name></wpt>"

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun fmt(v: Double) = Units.fixed(v, 6)

    /** UTC ISO 8601 without a platform date library, so this stays common code. */
    fun iso(millis: Long): String {
        val days = millis.floorDiv(86_400_000L)
        val ms = millis.mod(86_400_000L)
        val z = days + 719_468
        val era = z.floorDiv(146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val y = yoe + era * 400 + if (m <= 2) 1 else 0
        fun two(v: Long) = v.toString().padStart(2, '0')
        return "${y}-${two(m)}-${two(d)}T${two(ms / 3_600_000)}:${two(ms / 60_000 % 60)}:${two(ms / 1000 % 60)}Z"
    }
}
