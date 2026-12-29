package nz.bushline.shared.search

import nz.bushline.shared.doc.JsonBytes
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import kotlin.math.*

/** A Gazetteer position is a label point for a river or an area, never its boundary or an entrance. */
data class NamedPlace(
    val name: String,
    val at: LatLon,
    val kind: String,
    val district: String?,
    val shape: String,
    val official: Boolean,
    val matchedAlias: String? = null,
)

/**
 * The same spelling rules apply to DOC, saved items and NZGB names, and to the website (`fold`). Keep the
 * original for display, and never make a key of a key. New rules need a new version of the app's kept index.
 */
fun searchKey(text: String): String = buildString(text.length) {
    var space = false
    var word = 0
    for (letter in text) {
        val c = when (val lower = letter.lowercaseChar()) {
            'ā', 'á', 'à', 'â', 'ä' -> 'a'
            'ē', 'é', 'è', 'ê', 'ë' -> 'e'
            'ī', 'í', 'ì', 'î', 'ï' -> 'i'
            'ō', 'ó', 'ò', 'ô', 'ö' -> 'o'
            'ū', 'ú', 'ù', 'û', 'ü' -> 'u'
            '’', '\'', in '\u0300'..'\u036f' -> continue
            else -> lower
        }
        if (!c.isLetterOrDigit()) { space = isNotEmpty(); continue }
        if (space) { endWord(word, last = false); append(' '); word = length; space = false }
        append(c)
    }
    endWord(word, last = true)
}

/** One form for words that the Topo map, the Gazetteer and DOC shorten differently. */
private fun StringBuilder.endWord(start: Int, last: Boolean) {
    val key = when (val word = substring(start)) {
        "mt" -> "mount"
        "mts" -> "mountains"
        "tk" -> "track"
        "tks" -> "tracks"
        "stm" -> "stream"
        // It may also be a street, or the start of "Stewart" while that is typed. So a saint's key has both forms.
        "st" -> if (last) return else "st saint"
        "saint" -> "st saint"
        // Biv, bivvy and bivouac, however much of the word is typed.
        else -> if (word.startsWith("biv")) "biv" else return
    }
    setLength(start)
    append(key)
}

/**
 * The national gazetteer. Coordinates in millionths of a degree (the precision published by the
 * builder), offsets and one dictionary code per feature. All search keys share one string, so a
 * miss is one indexOf and only the short list of winners allocates names and location details.
 * [write] and [read] let storage keep the columns directly instead of the 12 MB GeoJSON.
 */
class Gazetteer private constructor(
    private val rows: IntArray,
    private val names: String,
    private val keys: String,
    private val kinds: List<String>,
) {
    val size get() = rows.size / STRIDE
    private val town = BooleanArray(kinds.size) { i ->
        kinds[i].startsWith("City\t") || kinds[i].startsWith("Town\t")
    }

    data class Hit(val place: NamedPlace, val distance: Double, val rank: Int)

    private fun at(row: Int) = LatLon(rows[row + LAT] / SCALE, rows[row + LON] / SCALE)

    /** The name, then its aliases. */
    private fun labels(row: Int): List<String> {
        val end = if (row + STRIDE < rows.size) rows[row + STRIDE + NAME] else names.length
        return names.substring(rows[row + NAME], end).split('\t')
    }

    private fun place(row: Int, alias: Int): NamedPlace {
        val labels = labels(row)
        val fields = kinds[rows[row + KIND]].split('\t')
        return NamedPlace(labels.first(), at(row), fields[0], fields[1].ifEmpty { null }, fields[2],
            fields[3] == "1", labels.getOrNull(alias)?.takeIf { alias > 0 })
    }

    /** Scan the compact integer columns without a second spatial index. Reject
     * outside a spherical cap's bounds before making points or doing trigonometry. */
    fun nearby(centre: LatLon, metres: Double, limit: Int = 6): List<Hit> {
        if (limit <= 0 || metres < 0 || !metres.isFinite()) return emptyList()
        val lat = (centre.lat * SCALE).roundToInt()
        val lon = (centre.lon * SCALE).roundToInt()
        val arc = metres / Geodesy.EARTH_RADIUS_M
        val dy = (min(180.0, Geodesy.toDegrees(arc)) * SCALE).toInt() + 2
        val north = Geodesy.toRadians(abs(centre.lat))
        val dx = if (arc + north >= PI / 2) 180_000_000 else
            (Geodesy.toDegrees(asin((sin(arc) / cos(north)).coerceIn(0.0, 1.0))) * SCALE).toInt() + 2
        val best = ArrayList<Candidate>(minOf(limit, size))
        for (row in rows.indices step STRIDE) {
            if (abs(rows[row + LAT] - lat) > dy) continue
            val gap = abs(rows[row + LON] - lon)
            if (min(gap, 360_000_000 - gap) > dx) continue
            val distance = Geodesy.distance(centre, at(row))
            if (distance > metres) continue
            var index = best.size
            while (index > 0 && best[index - 1].distance > distance) index--
            if (index >= limit) continue
            if (best.size == limit) best.removeAt(limit - 1)
            best.add(index, Candidate(row, 0, 0, distance))
        }
        return best.map { Hit(place(it.row, 0), it.distance, it.rank) }
    }

    /** Whole names before prefixes, word starts before fragments. Distance breaks ties within each group. */
    fun search(query: String, centre: LatLon, limit: Int = 12): List<Hit> {
        val q = searchKey(query)
        if (q.isEmpty() || limit <= 0) return emptyList()
        val best = ArrayList<Candidate>(minOf(limit, size))
        var start = 0
        while (true) {
            var pos = keys.indexOf(q, start)
            if (pos < 0) break
            // Upper bound on the start of a feature. Its aliases cannot crowd out another feature.
            var lo = 0
            var hi = size
            while (lo + 1 < hi) {
                val mid = (lo + hi) ushr 1
                if (rows[mid * STRIDE + KEY] <= pos) lo = mid else hi = mid
            }
            val row = lo * STRIDE
            start = if (hi == size) keys.length else rows[hi * STRIDE + KEY]
            var rank = Int.MAX_VALUE
            var match = 0
            var alias = 0
            var label = rows[row + KEY]
            while (pos in label until start) {
                val end = keys.indexOf('\t', label)
                if (end < pos) { label = end + 1; alias++; continue }
                val score = when {
                    pos == label && pos + q.length == end -> 0
                    pos == label -> 2
                    keys[pos - 1] == ' ' -> 4
                    else -> 6
                } + if (alias > 0) 1 else 0
                if (score < rank) { rank = score; match = alias }
                if (rank == 0 || end + 1 >= start) break
                label = end + 1
                alias++
                pos = keys.indexOf(q, label)
            }
            if (best.size == limit && rank > 0 && rank > best.last().rank) continue
            val metres = Geodesy.distance(centre, at(row))
            // A distant historical namesake shouldn't hide a town. Keep an exact local feature
            // ahead of a settlement across the country when the map is already on that feature.
            if (rank == 0 && (metres < 20_000 || town[rows[row + KIND]])) rank = -1
            var index = best.size
            while (index > 0) {
                val prev = best[index - 1]
                if (prev.rank < rank || (prev.rank == rank && prev.distance <= metres)) break
                index--
            }
            if (index < limit) {
                if (best.size == limit) best.removeAt(limit - 1)
                best.add(index, Candidate(row, match, rank, metres))
            }
        }
        return best.map { Hit(place(it.row, it.alias), it.distance, it.rank) }
    }

    private class Candidate(val row: Int, val alias: Int, val rank: Int, val distance: Double)

    /** The same names with keys by today's rules, for an index written under older ones. */
    fun rekeyed(): Gazetteer {
        val fresh = rows.copyOf()
        val text = StringBuilder(keys.length)
        for (row in rows.indices step STRIDE) {
            fresh[row + KEY] = text.length
            labels(row).forEach { text.append(searchKey(it)).append('\t') }
        }
        return Gazetteer(fresh, names, text.toString(), kinds)
    }

    /** Length-delimited columns. The caller supplies the file format version, checksum and compression. */
    fun write(int: (Int) -> Unit, text: (String) -> Unit, block: (IntArray) -> Unit = { it.forEach(int) }) {
        int(size)
        block(rows)
        text(names)
        text(keys)
        int(kinds.size)
        kinds.forEach(text)
    }

    companion object {
        private const val STRIDE = 5
        private const val LAT = 0
        private const val LON = 1
        private const val NAME = 2
        private const val KEY = 3
        private const val KIND = 4
        private const val SCALE = 1_000_000.0
        private const val MAX_ROWS = 200_000

        fun read(int: () -> Int, text: () -> String, readBlock: (Int) -> IntArray = { n -> IntArray(n) { int() } }): Gazetteer {
            val count = int().also { require(it in 1..MAX_ROWS) }
            val rows = readBlock(STRIDE * count)
            require(rows.size == STRIDE * count)
            val names = text()
            val keys = text()
            val kinds = List(int().also { require(it in 1..count) }) { text().also { s -> require(s.count { it == '\t' } == 3) } }
            require(rows[NAME] == 0 && rows[KEY] == 0 && keys.lastOrNull() == '\t')
            for (row in rows.indices step STRIDE) {
                require(rows[row + LAT] in -90_000_000..90_000_000 && rows[row + LON] in -180_000_000..180_000_000)
                require(rows[row + NAME] in names.indices && rows[row + KEY] in keys.indices && rows[row + KIND] in kinds.indices)
                if (row > 0) {
                    require(rows[row + NAME] > rows[row - STRIDE + NAME] && rows[row + KEY] > rows[row - STRIDE + KEY])
                    require(keys[rows[row + KEY] - 1] == '\t')
                }
            }
            return Gazetteer(rows, names, keys, kinds)
        }

        /** Read only the fields that search uses, one verified feature at a time. */
        fun build(bytes: ByteArray, expected: Int): Gazetteer {
            require(expected in 1..MAX_ROWS)
            val rows = IntArray(expected * STRIDE)
            val names = StringBuilder(expected * 16)
            val keys = StringBuilder(expected * 16)
            val kinds = linkedMapOf<String, Int>()
            val json = JsonBytes(bytes)
            var count = 0
            var collection = false
            json.obj { key -> when (key) {
                "type" -> collection = json.string() == "FeatureCollection"
                "features" -> json.array {
                    require(count < expected)
                    var name = ""
                    var type = ""
                    var district = ""
                    var shape = ""
                    var official = false
                    var point = false
                    var at: LatLon? = null
                    var aliases: MutableList<String>? = null
                    json.obj { field -> when (field) {
                        "geometry" -> json.obj { part -> when (part) {
                            "type" -> point = json.string() == "Point"
                            "coordinates" -> {
                                json.expect('[')
                                val lon = json.number()
                                json.expect(',')
                                at = LatLon(json.number(), lon)
                                json.expect(']')
                            }
                            else -> json.skip()
                        } }
                        "properties" -> json.obj { prop -> when (prop) {
                            "name" -> name = json.string()
                            "type" -> type = json.string()
                            "district" -> district = json.text().orEmpty()
                            "geom" -> shape = json.string()
                            "official" -> official = json.text() == "true"
                            "alt" -> json.array {
                                json.obj { k -> if (k == "name") {
                                    val alt = json.string()
                                    if (alt.isNotBlank()) (aliases ?: mutableListOf<String>().also { aliases = it }).add(alt)
                                } else json.skip() }
                            }
                            else -> json.skip()
                        } }
                        else -> json.skip()
                    } }
                    require(point && name.isNotBlank() && type.isNotBlank() && (shape == "point" || shape == "line" || shape == "polygon"))
                    require('\t' !in name && '\t' !in type && '\t' !in district)
                    val p = requireNotNull(at)
                    val row = count++ * STRIDE
                    rows[row + LAT] = (p.lat * SCALE).roundToInt()
                    rows[row + LON] = (p.lon * SCALE).roundToInt()
                    rows[row + NAME] = names.length
                    rows[row + KEY] = keys.length
                    val code = "$type\t$district\t$shape\t${if (official) 1 else 0}"
                    rows[row + KIND] = kinds.getOrPut(code) { kinds.size }
                    names.append(name)
                    keys.append(searchKey(name)).append('\t')
                    aliases?.forEach { alt ->
                        require('\t' !in alt)
                        names.append('\t').append(alt)
                        keys.append(searchKey(alt)).append('\t')
                    }
                }
                else -> json.skip()
            } }
            require(collection && count == expected && json.peek() == -1)
            return Gazetteer(rows, names.toString(), keys.toString(), kinds.keys.toList())
        }
    }
}
