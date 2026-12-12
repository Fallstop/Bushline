package nz.bushline.shared.gpx

import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.ExchangeStroke
import nz.bushline.shared.plan.LegRun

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
data class GpxLine(
    val kind: Kind, val name: String?, val desc: String?, val type: String?, val segments: List<List<Pt>>,
    /** Only Bushline's own marked segments have entries. Ordinary GPX takes the original fast path. */
    val runs: Map<Int, List<LegRun>> = emptyMap(),
) {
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
    /** Tracks and routes; each becomes a row in the preview and possibly a route of its own. */
    val maxLines: Int = 200,
    /** Track segments in the whole file; each becomes a leg, a gap and a numbered point when saved. */
    val maxSegments: Int = 200,
    val maxDepth: Int = 64,
    val maxText: Int = 4_000,
    val maxChanges: Int = 8_192,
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
        GpxResult.Read(Parse(XmlScanner(utf8, start, limits.maxDepth, limits.maxText), limits).file())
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
        private var segmentCount = 0
        private var changeCount = 0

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
                    "trk" -> track(creator == "Bushline")
                    "rte" -> route()
                    else -> skip()
                }
            }
            if (lines.isEmpty() && waypoints.isEmpty()) throw GpxFailure(if (bad + zero > 0) GpxProblem.NoUsablePoints else GpxProblem.Empty)
            return GpxFile(version, creator, name, desc, lines, waypoints, LeftOut(bad, zero, short, empty))
        }

        /** An unusable fix breaks a line. Never make an edge or climb across the gap. */
        private inner class Pieces(val bushline: Boolean = false) {
            val fields = Fields()
            val segments = mutableListOf<List<Pt>>()
            val runs = mutableMapOf<Int, List<LegRun>>()
            private var part = mutableListOf<Pt>()
            private val changes = mutableListOf<Pair<Int, ExchangeStroke>>()
            private var isolated = 0

            fun position() {
                val valid = point { p, f ->
                    if (bushline && part.isNotEmpty() && f.type != null) {
                        ExchangeStroke.read(f.type)?.let { tag ->
                            if (tag != (changes.lastOrNull()?.second ?: ExchangeStroke.plain)) {
                                if (++changeCount > limits.maxChanges) throw GpxFailure(GpxProblem.TooManyChanges(limits.maxChanges))
                                changes += part.lastIndex to tag
                            }
                        }
                    }
                    part += counted(p)
                }
                if (!valid) finishPart()
            }

            fun finishPart() {
                if (part.isEmpty()) return
                if (part.size >= 2) {
                    if (++segmentCount > limits.maxSegments) throw GpxFailure(GpxProblem.TooManySegments(limits.maxSegments))
                    if (changes.isNotEmpty()) runs[segments.size] = ExchangeStroke.runs(part, changes)
                    segments += part
                } else if (bushline && part[0].t != null) {
                    // A pause or lost GPS can leave a single timestamped fix in a recording.
                    val title = fields.name ?: name ?: "Walk"
                    addWaypoint(GpxWaypoint(part[0], "$title · Fix ${++isolated}", null, null, null))
                } else short++
                part = mutableListOf()
                changes.clear()
            }

            fun save(kind: GpxLine.Kind) {
                if (segments.isNotEmpty() || isolated == 0) addLine(kind, fields, segments, runs)
            }
        }

        private fun track(bushline: Boolean) {
            val line = Pieces(bushline)
            children { el ->
                if (el == "trkseg") {
                    val before = points
                    children { p -> if (p == "trkpt") line.position() else skip() }
                    line.finishPart()
                    if (points == before) short++
                } else line.fields.take(el)
            }
            line.save(GpxLine.Kind.TRACK)
        }

        private fun route() {
            val line = Pieces()
            children { el -> if (el == "rtept") line.position() else line.fields.take(el) }
            line.finishPart()
            line.save(GpxLine.Kind.ROUTE)
        }

        private fun addLine(kind: GpxLine.Kind, f: Fields, segments: List<List<Pt>>, runs: Map<Int, List<LegRun>> = emptyMap()) {
            if (segments.isEmpty()) { empty++; return }
            if (lines.size >= limits.maxLines) throw GpxFailure(GpxProblem.TooManyLines(limits.maxLines))
            lines += GpxLine(kind, f.name, f.desc ?: f.cmt, f.type, segments, runs)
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
        private inline fun point(use: (Pt, Fields) -> Unit): Boolean {
            val lat = sc.attr("lat")?.let(::decimal)
            val lon = sc.attr("lon")?.let(::decimal)
            val f = Fields()
            children { el -> f.take(el) }
            when {
                lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0 -> bad++
                // A device without a fix writes 0, 0; drawing it would add a line to the Gulf of Guinea.
                lat == 0.0 && lon == 0.0 -> zero++
                else -> {
                    use(Pt(lat, lon, f.ele, f.time), f)
                    return true
                }
            }
            return false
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
                    "ele" -> ele = text()?.let(::decimal)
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
            var cut = false
            while (true) {
                when (sc.next()) {
                    XmlScanner.Event.TEXT -> {
                        val o = out ?: StringBuilder().also { out = it }
                        if (o.length <= limits.maxText) { o.append(sc.text(limits.maxText + 1)); cut = cut || sc.textCut } else cut = true
                    }
                    XmlScanner.Event.START -> skip()
                    XmlScanner.Event.END, XmlScanner.Event.EOF -> return out?.toString()
                        ?.let { if (cut || it.length > limits.maxText) it.take(limits.maxText - 1).trimEnd() + "…" else it }?.trim()?.ifEmpty { null }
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

/**
 * A plain decimal such as "-41.2865" or "1.2e3". toDoubleOrNull screens every string with a large
 * regex first, which on Android's regex engine dominated reading a big track.
 */
internal fun decimal(text: String): Double? {
    val s = text.trim()
    if (s.isEmpty() || s.length > 40 || s.any { it !in "0123456789+-.eE" }) return null
    return try { s.toDouble().takeIf { it.isFinite() } } catch (e: NumberFormatException) { null }
}

/**
 * ISO 8601 times as GPX writes them; a time without a zone is UTC, as the GPX schema says. Read by
 * hand rather than by regex: a track has a time per point, and Android's regex engine is slow.
 */
object GpxTime {
    fun parse(text: String): Long? {
        val s = text.trim()
        var i = 0
        fun num(n: Int): Int? {
            if (i + n > s.length) return null
            var v = 0
            repeat(n) { val c = s[i + it]; if (c !in '0'..'9') return null; v = v * 10 + (c - '0') }
            i += n
            return v
        }
        fun take(c: Char) = (i < s.length && s[i] == c).also { if (it) i++ }
        val y = num(4) ?: return null
        if (!take('-')) return null
        val mo = num(2) ?: return null
        if (!take('-')) return null
        val d = num(2) ?: return null
        var h = 0; var mi = 0; var sec = 0; var ms = 0
        if (take('T') || take(' ')) {
            h = num(2) ?: return null
            if (!take(':')) return null
            mi = num(2) ?: return null
            if (take(':')) {
                sec = num(2) ?: return null
                if (take('.') || take(',')) {
                    var digits = 0
                    while (i < s.length && s[i] in '0'..'9') { if (digits < 3) ms = ms * 10 + (s[i] - '0'); digits++; i++ }
                    if (digits == 0) return null
                    repeat(maxOf(0, 3 - digits)) { ms *= 10 }
                }
            }
        }
        while (i < s.length && s[i] == ' ') i++
        val offsetMin = when {
            i == s.length -> 0
            take('Z') -> 0
            i < s.length && (s[i] == '+' || s[i] == '-') -> {
                val sign = if (s[i++] == '-') -1 else 1
                val oh = num(2) ?: return null
                take(':')
                val om = if (i < s.length) num(2) ?: return null else 0
                if (oh > 14 || om > 59) return null
                sign * (oh * 60 + om)
            }
            else -> return null
        }
        if (i != s.length || mo !in 1..12 || d !in 1..daysIn(y, mo) || h > 23 || mi > 59 || sec > 60) return null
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
