package nz.bushline.shared.plan

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import kotlin.math.abs

/** Parsing is local. Only recognised URL forms can supply coordinates, never two numbers in a name. */
internal object CoordinateInput {
    private const val DEC = """[+\-]?\d{1,3}(?:\.\d+)?"""
    private const val GRID = """\d{7}(?:\.\d+)?"""
    private val grid = Regex("""(?:NZTM(?:2000)?\s*)?([EN]?)\s*($GRID)([EN]?)\s*[,; ]\s*([EN]?)\s*($GRID)\s*([EN]?)""")
    private val plain = Regex("""($DEC)°?\s*[,; ]\s*($DEC)°?""")
    private val number = Regex(DEC)
    private val labels = Regex("[NSEW]")
    private val uriPair = Regex("""(?:[?&](?:Q|QUERY|LL)=|/@|#MAP=\d+(?:\.\d+)?/|[?&]MLAT=)($DEC)(?:,|/|&MLON=)\s*($DEC)(?=[,&#/()]|$)""")
    private val angle = Regex("""($DEC)(?:\s*°)?(?:\s+(\d{1,2}(?:\.\d+)?)(?:\s*')?(?:\s+(\d{1,2}(?:\.\d+)?)\s*"?)?)?""")
    private val white = Regex("""\s+""")

    fun parse(input: String): LatLon? {
        if (input.length > 2048 || input.none { it in '0'..'9' }) return null
        val text = input.trim().uppercase().replace('−', '-').replace('º', '°')
        if (text.startsWith("GEO:") || text.startsWith("HTTPS://") || text.startsWith("HTTP://")) {
            val url = text.replace("%2C", ",").replace("%20", " ")
            val pair = uriPair.find(url)
            if (pair != null) return latLon(pair.groupValues[1].toDouble(), pair.groupValues[2].toDouble())
            if (!url.startsWith("GEO:")) return null
            val fields = url.substringAfter("GEO:").substringBefore('?').substringBefore(';').split(',')
            if (fields.size !in 2..3 || !fields.all { number.matches(it.trim()) }) return null
            return latLon(fields[0].toDouble(), fields[1].toDouble())
        }
        val t = text.replace(white, " ")
        grid.matchEntire(t)?.let { match ->
            val (beforeA, a, afterA, beforeB, b, afterB) = match.destructured
            val first = a.toDouble()
            val second = b.toDouble()
            val eastFirst = first < second
            val e = minOf(first, second)
            val n = maxOf(first, second)
            val firstAxis = beforeA + afterA
            val secondAxis = beforeB + afterB
            if (firstAxis.isNotEmpty() && firstAxis != if (eastFirst) "E" else "N") return null
            if (secondAxis.isNotEmpty() && secondAxis != if (eastFirst) "N" else "E") return null
            if (e !in 1_000_000.0..2_200_000.0 || n !in 4_700_000.0..6_300_000.0) return null
            // East of the date line is no part of the map with this grid.
            return Nztm.inverse(NztmPoint(e, n)).takeIf { it.lon > 0 }
        }
        plain.matchEntire(t)?.let { m ->
            val a = m.groupValues[1].toDouble()
            val b = m.groupValues[2].toDouble()
            return if (a in 160.0..180.0 && b in -55.0..-28.0) latLon(b, a) else latLon(a, b)
        }
        val marks = labels.findAll(t).take(3).toList()
        if (marks.isEmpty() && ',' in t && '°' in t && t.count { it == ',' } == 1) {
            return latLon(value(t.substringBefore(','), null) ?: return null, value(t.substringAfter(','), null) ?: return null)
        }
        if (marks.size != 2) return null
        val a = marks.first().range.first
        val b = marks.last().range.first
        val latFirst = t[a] in "NS"
        if (latFirst == (t[b] in "NS")) return null
        val (first, second) = when {
            a == 0 -> t.substring(1, b).trimEnd(' ', ',', ';') to t.substring(b + 1)
            b == t.lastIndex -> t.substring(0, a) to t.substring(a + 1, b).trimStart(' ', ',', ';')
            else -> return null
        }
        val x = value(first, t[a]) ?: return null
        val y = value(second, t[b]) ?: return null
        return if (latFirst) latLon(x, y) else latLon(y, x)
    }

    private fun value(raw: String, side: Char?): Double? {
        val s = raw.replace('′', '\'').replace('’', '\'').replace('″', '"').replace('”', '"')
            .replace("°", "° ").replace("'", "' ").trim()
        val m = angle.matchEntire(s) ?: return null
        val degrees = m.groupValues[1]
        val minutes = m.groupValues[2]
        val seconds = m.groupValues[3]
        if (minutes.isNotEmpty() && '.' in degrees || seconds.isNotEmpty() && '.' in minutes) return null
        val min = minutes.toDoubleOrNull() ?: 0.0
        val sec = seconds.toDoubleOrNull() ?: 0.0
        if (min >= 60 || sec >= 60) return null
        val negative = side == 'S' || side == 'W'
        if (side != null && (degrees.startsWith('-') && !negative || degrees.startsWith('+') && negative)) return null
        val magnitude = abs(degrees.toDouble()) + min / 60 + sec / 3600
        return if (negative || degrees.startsWith('-')) -magnitude else magnitude
    }

    private fun latLon(lat: Double, lon: Double) =
        if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) LatLon(lat, lon) else null
}
