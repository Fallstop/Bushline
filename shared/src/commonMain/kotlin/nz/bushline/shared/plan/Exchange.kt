package nz.bushline.shared.plan

import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import kotlin.math.roundToLong

/** Getting points and lines in and out of Bushline in forms other tools read. */
object Exchange {
    /** Plain text that reads well in a message and still carries both NZ grid and lat/lon. */
    fun placeText(name: String, p: LatLon): String {
        val g = if (p in Nztm.mapRegion) Nztm.forward(p) else null
        return listOfNotNull(
            name,
            coordinates(p),
            g?.let { "NZTM E ${it.easting.roundToLong()} N ${it.northing.roundToLong()}" },
            "https://www.openstreetmap.org/?mlat=${fmt(p.lat)}&mlon=${fmt(p.lon)}#map=16/${fmt(p.lat)}/${fmt(p.lon)}",
        ).joinToString("\n")
    }

    fun coordinates(p: LatLon) = "${fmt(p.lat)}, ${fmt(p.lon)}"

    /** geo: URI so other map apps can open the point directly. */
    fun geoUri(name: String, p: LatLon) = "geo:${fmt(p.lat)},${fmt(p.lon)}?q=${fmt(p.lat)},${fmt(p.lon)}(${name.replace(Regex("[()\\n]"), " ")})"

    fun routeGpx(r: SavedRoute): String = buildString { writeRoute(r, this) }

    /** Stream into a buffered writer. No copy of a long track or the complete XML is required. */
    fun writeRoute(r: SavedRoute, out: Appendable) = out.gpx(r.name) {
        require(r.archive == null) { "Open the full route before export" }
        r.waypoints.forEachIndexed { i, w -> append(wpt(w.latLon, r.pointNames[i] ?: "${i + 1}", ROUTE_POINT, time = w.t)) }
        append("<trk><name>").append(esc(r.name)).append("</name>")
        forSegments(r.legs, start = { append("<trkseg>") }, end = { append("</trkseg>") }) { p, type ->
            append("<trkpt lat=\"").append(coord(p.lat)).append("\" lon=\"").append(coord(p.lon)).append('"')
            if (p.ele == null && p.t == null && type == null) append("/>") else {
                append(">")
                p.ele?.let { append("<ele>").append(height(it)).append("</ele>") }
                p.t?.let { append("<time>").append(iso(it)).append("</time>") }
                type?.let { append("<type>").append(it).append("</type>") }
                append("</trkpt>")
            }
        }
        append("</trk>")
    }

    /** Marks a route's own points, so importing the file back doesn't offer them as places. */
    const val ROUTE_POINT = "Route point"

    /** Preserve imported breaks, but don't repeat a shared vertex on adjacent routed legs. */
    private inline fun forSegments(legs: List<Leg>, start: () -> Unit, end: () -> Unit, vertex: (Pt, String?) -> Unit) {
        var open = false
        var previous = ExchangeStroke.plain
        for ((i, leg) in legs.withIndex()) {
            val gap = RoutePlanner.isGap(legs, i)
            val prev = legs.getOrNull(i - 1)
            val nextPart = leg.mode == LegMode.IMPORTED && prev?.mode == LegMode.IMPORTED &&
                (leg.filePart == null || leg.filePart != prev.filePart)
            if (gap || nextPart) {
                if (open) end()
                open = false
                if (gap) continue
            }
            if (leg.points.isEmpty()) continue
            if (!open) {
                start()
                open = true
                previous = ExchangeStroke.plain
                vertex(leg.points.first(), null)
            }
            for ((run, points) in leg.runLines()) {
                val stroke = ExchangeStroke.of(leg.mode, run)
                for (p in 1 until points.size) {
                    vertex(points[p], if (stroke == previous) null else stroke.type)
                    previous = stroke
                }
            }
        }
        if (open) end()
    }

    fun segments(legs: List<Leg>): List<List<Pt>> {
        val out = mutableListOf<MutableList<Pt>>()
        forSegments(legs, start = { out.add(mutableListOf()) }, end = {}) { p, _ -> out.last().add(p) }
        return out
    }

    fun recordingGpx(r: RecordingSummary): String = buildString { writeRecording(r, this) }

    /** Each run is its own segment, so a gap in the recording stays a gap in the file. */
    fun writeRecording(r: RecordingSummary, out: Appendable) = out.gpx(r.title) {
        check(r.index == null) { "Open the walk before exporting it" }
        append("<trk><name>").append(esc(r.title)).append("</name>")
        for (run in r.runs) {
            if (run.isEmpty()) continue
            append("<trkseg>")
            for (p in run) append("<trkpt lat=\"").append(fmt(p.at.lat)).append("\" lon=\"").append(fmt(p.at.lon))
                .append("\"><time>").append(iso(p.wallMillis)).append("</time></trkpt>")
            append("</trkseg>")
        }
        append("</trk>")
    }

    fun placeGpx(name: String, p: LatLon): String = buildString { gpx(name) { append(wpt(p, name)) } }

    /** GPX keeps a saved waypoint’s note, timestamp and altitude. Text shares contain just name and position. */
    fun placeGpx(place: SavedPlace): String = buildString { writePlaces(place.name, listOf(place), this) }

    fun writePlaces(title: String, places: List<SavedPlace>, out: Appendable) = out.gpx(title) {
        for (place in places) append(wpt(place.at.latLon, place.name, note = place.note, time = place.at.t))
    }

    /** Decimal degrees, degrees and minutes/seconds, NZTM, geo URIs and common map links. */
    fun parse(text: String): LatLon? = CoordinateInput.parse(text)

    private inline fun Appendable.gpx(name: String, body: Appendable.() -> Unit) {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<gpx version="1.1" creator="Bushline" xmlns="http://www.topografix.com/GPX/1/1">""")
        append("<metadata><name>${esc(name)}</name></metadata>")
        body()
        append("</gpx>\n")
    }

    private fun wpt(p: LatLon, name: String, type: String? = null, note: String? = null, time: Long? = null) = buildString {
        append("<wpt lat=\"${coord(p.lat)}\" lon=\"${coord(p.lon)}\">")
        p.ele?.let { append("<ele>${height(it)}</ele>") }
        time?.let { append("<time>${iso(it)}</time>") }
        append("<name>${esc(name)}</name>")
        note?.takeIf { it.isNotBlank() }?.let { append("<desc>${esc(it)}</desc>") }
        type?.let { append("<type>${esc(it)}</type>") }
        append("</wpt>")
    }

    private fun esc(s: String) = s.filter { it >= ' ' || it == '\t' || it == '\n' || it == '\r' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun fmt(v: Double) = Units.fixed(v, 6)

    /** Seven places (about 1 cm) in GPX, so an imported line goes back out as precisely as most apps write it. */
    private fun coord(v: Double) = Units.fixed(v, 7)

    private fun height(v: Double) = Units.fixed(v, 2).trimEnd('0').trimEnd('.')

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
        val frac = if (ms % 1000 == 0L) "" else "." + (ms % 1000).toString().padStart(3, '0')
        return "${y}-${two(m)}-${two(d)}T${two(ms / 3_600_000)}:${two(ms / 60_000 % 60)}:${two(ms / 1000 % 60)}${frac}Z"
    }
}
