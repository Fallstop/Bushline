package nz.bushline.shared.gpx

import nz.bushline.shared.plan.Pt

/** What a GPX file holds, as written: nothing is snapped, smoothed or filled in. */
data class GpxFile(
    val version: String?,
    val creator: String?,
    val name: String?,
    val desc: String?,
    val lines: List<GpxLine>,
    val waypoints: List<GpxWaypoint>,
    val leftOut: LeftOut,
)

/** A `trk` or an `rte`. A route is always one segment; a track keeps its segments apart. */
data class GpxLine(val kind: Kind, val name: String?, val desc: String?, val type: String?, val segments: List<List<Pt>>) {
    enum class Kind { TRACK, ROUTE }
    val pointCount: Int get() = segments.sumOf { it.size }
}

data class GpxWaypoint(val at: Pt, val name: String?, val desc: String?, val type: String?, val sym: String?)

/** Parts of the file that could not be used, counted so the preview can say so. */
data class LeftOut(val badCoordinates: Int = 0, val zeroZero: Int = 0, val shortSegments: Int = 0, val emptyLines: Int = 0) {
    val any: Boolean get() = badCoordinates + zeroZero + shortSegments + emptyLines > 0
}

data class GpxLimits(
    val maxBytes: Long = 25L * 1024 * 1024,
    val maxPoints: Int = 100_000,
    val maxWaypoints: Int = 5_000,
    val maxDepth: Int = 64,
    val maxText: Int = 4_000,
)

sealed interface GpxResult {
    data class Read(val file: GpxFile) : GpxResult
    data class Failed(val problem: GpxProblem) : GpxResult
}

/** GPX 1.0 and 1.1, by local element names, so namespaces and prefixes don't matter. */
object GpxReader {
    fun read(bytes: ByteArray, limits: GpxLimits = GpxLimits()): GpxResult = try {
        if (bytes.size > limits.maxBytes) throw GpxFailure(GpxProblem.TooLarge(bytes.size.toLong(), limits.maxBytes))
        GpxProblem.sniff(bytes)?.let { throw GpxFailure(GpxProblem.NotGpx(it)) }
        val (utf8, start) = TextEncoding.toUtf8(bytes)
        GpxResult.Read(Parse(XmlScanner(utf8, start, limits.maxDepth), limits).file())
    } catch (e: GpxFailure) {
        GpxResult.Failed(e.problem)
    }

    private class Parse(private val sc: XmlScanner, private val limits: GpxLimits) {
        private var name: String? = null
        private var desc: String? = null
        private val lines = mutableListOf<GpxLine>()
        private val waypoints = mutableListOf<GpxWaypoint>()
        private var points = 0
        private var bad = 0
        private var zero = 0
        private var short = 0
        private var empty = 0

        fun file(): GpxFile {
            var ev = sc.next()
            while (ev == XmlScanner.Event.TEXT) ev = sc.next()
            if (ev != XmlScanner.Event.START) throw GpxFailure(GpxProblem.NotGpx(GpxProblem.Format.NOT_XML))
            if (sc.name != "gpx") throw GpxFailure(GpxProblem.NotGpx(GpxProblem.rootFormat(sc.name)))
            val version = sc.attr("version")
            val creator = sc.attr("creator")?.trim()?.ifEmpty { null }
            children { el ->
                when (el) {
                    "metadata" -> children { m -> when (m) { "name" -> name = text(); "desc" -> desc = text(); else -> skip() } }
                    // GPX 1.0 keeps these directly under <gpx>.
                    "name" -> name = text()
                    "desc" -> desc = text()
                    "wpt" -> point { p, f -> addWaypoint(GpxWaypoint(p, f.name, f.desc ?: f.cmt, f.type, f.sym)) }
                    "trk" -> track()
                    "rte" -> route()
                    else -> skip()
                }
            }
            if (lines.isEmpty() && waypoints.isEmpty()) throw GpxFailure(if (bad + zero > 0) GpxProblem.NoUsablePoints else GpxProblem.Empty)
            return GpxFile(version, creator, name, desc, lines, waypoints, LeftOut(bad, zero, short, empty))
        }

        private fun track() {
            val f = Fields()
            val segments = mutableListOf<List<Pt>>()
            children { el ->
                when (el) {
                    "trkseg" -> {
                        val seg = mutableListOf<Pt>()
                        children { p -> if (p == "trkpt") point { pt, _ -> seg += counted(pt) } else skip() }
                        if (seg.size >= 2) segments += seg else short++
                    }
                    else -> f.take(el)
                }
            }
            addLine(GpxLine.Kind.TRACK, f, segments)
        }

        private fun route() {
            val f = Fields()
            val seg = mutableListOf<Pt>()
            children { el -> if (el == "rtept") point { pt, _ -> seg += counted(pt) } else f.take(el) }
            if (seg.size == 1) short++
            addLine(GpxLine.Kind.ROUTE, f, if (seg.size >= 2) listOf(seg) else emptyList())
        }

        private fun addLine(kind: GpxLine.Kind, f: Fields, segments: List<List<Pt>>) {
            if (segments.isEmpty()) empty++ else lines += GpxLine(kind, f.name, f.desc ?: f.cmt, f.type, segments)
        }

        private fun addWaypoint(w: GpxWaypoint) {
            if (waypoints.size >= limits.maxWaypoints) throw GpxFailure(GpxProblem.TooManyWaypoints(limits.maxWaypoints))
            waypoints += w
        }

        private fun counted(p: Pt): Pt {
            if (++points > limits.maxPoints) throw GpxFailure(GpxProblem.TooManyPoints(limits.maxPoints))
            return p
        }

        /** Reads one wpt, trkpt or rtept; [use] only sees points whose coordinates can be drawn. */
        private inline fun point(use: (Pt, Fields) -> Unit) {
            val lat = sc.attr("lat")?.trim()?.toDoubleOrNull()
            val lon = sc.attr("lon")?.trim()?.toDoubleOrNull()
            val f = Fields()
            children { el -> f.take(el) }
            when {
                lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0 -> bad++
                // A device without a fix writes 0, 0; drawing it would add a line to the Gulf of Guinea.
                lat == 0.0 && lon == 0.0 -> zero++
                else -> use(Pt(lat, lon, f.ele, f.time), f)
            }
        }

        private inner class Fields {
            var name: String? = null
            var desc: String? = null
            var cmt: String? = null
            var type: String? = null
            var sym: String? = null
            var ele: Double? = null
            var time: Long? = null

            fun take(el: String) {
                when (el) {
                    "name" -> name = text()
                    "desc" -> desc = text()
                    "cmt" -> cmt = text()
                    "type" -> type = text()
                    "sym" -> sym = text()
                    "ele" -> ele = text()?.toDoubleOrNull()?.takeIf { it.isFinite() }
                    "time" -> time = text()?.let(GpxTime::parse)
                    else -> skip()
                }
            }
        }

        /** Calls [each] for every child element; [each] must consume that child up to its end. */
        private inline fun children(each: (String) -> Unit) {
            while (true) {
                when (sc.next()) {
                    XmlScanner.Event.START -> each(sc.name)
                    XmlScanner.Event.END, XmlScanner.Event.EOF -> return
                    XmlScanner.Event.TEXT -> Unit
                }
            }
        }

        /** The text of a leaf element, trimmed; markup inside it is skipped, not read. */
        private fun text(): String? {
            var out: StringBuilder? = null
            while (true) {
                when (sc.next()) {
                    XmlScanner.Event.TEXT -> {
                        val t = sc.text(limits.maxText)
                        val o = out ?: StringBuilder().also { out = it }
                        if (o.length < limits.maxText) o.append(t)
                    }
                    XmlScanner.Event.START -> skip()
                    XmlScanner.Event.END, XmlScanner.Event.EOF -> return out?.toString()?.take(limits.maxText)?.trim()?.ifEmpty { null }
                }
            }
        }

        private fun skip() {
            var depth = 1
            while (depth > 0) {
                when (sc.next()) {
                    XmlScanner.Event.START -> depth++
                    XmlScanner.Event.END -> depth--
                    XmlScanner.Event.EOF -> return
                    XmlScanner.Event.TEXT -> Unit
                }
            }
        }
    }
}

/** ISO 8601 times as GPX writes them; a time without a zone is UTC, as the GPX schema says. */
object GpxTime {
    private val PATTERN = Regex("""^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2})(?:[.,](\d+))?)?)?\s*(Z|[+-]\d{2}(?::?\d{2})?)?$""")

    fun parse(s: String): Long? {
        val m = PATTERN.matchEntire(s.trim()) ?: return null
        val g = m.groupValues
        val y = g[1].toInt(); val mo = g[2].toInt(); val d = g[3].toInt()
        val h = g[4].ifEmpty { "0" }.toInt(); val mi = g[5].ifEmpty { "0" }.toInt(); val sec = g[6].ifEmpty { "0" }.toInt()
        if (mo !in 1..12 || d !in 1..daysIn(y, mo) || h > 23 || mi > 59 || sec > 60) return null
        val ms = g[7].take(3).padEnd(3, '0').toInt()
        val zone = g[8]
        val offsetMin = when {
            zone.isEmpty() || zone == "Z" -> 0
            else -> {
                val digits = zone.drop(1).replace(":", "")
                val oh = digits.take(2).toInt(); val om = digits.drop(2).ifEmpty { "0" }.toInt()
                if (oh > 14 || om > 59) return null
                (oh * 60 + om) * if (zone[0] == '-') -1 else 1
            }
        }
        val days = daysFromCivil(y.toLong(), mo, d)
        return ((days * 24 + h) * 60 + mi - offsetMin) * 60_000L + minOf(sec, 59) * 1000L + ms
    }

    private fun daysIn(y: Int, m: Int) = when (m) {
        2 -> if ((y % 4 == 0 && y % 100 != 0) || y % 400 == 0) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    private fun daysFromCivil(year: Long, m: Int, d: Int): Long {
        val y = if (m <= 2) year - 1 else year
        val era = y.floorDiv(400L)
        val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }
}
