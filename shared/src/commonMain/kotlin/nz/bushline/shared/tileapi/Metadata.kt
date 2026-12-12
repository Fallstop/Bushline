package nz.bushline.shared.tileapi

import kotlinx.serialization.json.*

const val JSON_LIMIT = 256 * 1024
const val INDEX_LIMIT = 8 * 1024 * 1024
// Compiled once: a release names thousands of archives, and compiling a pattern for each hash and date was
// two fifths of decoding the stored release at launch.
private val IDENTITY = Regex("[a-z0-9][a-z0-9._-]{0,63}")
private val TIMESTAMP = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z")
private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

fun identity(s: String): String = s.also { require(IDENTITY.matches(it)) }
fun hash(s: String): String = s.also { require(it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' }) }
data class Blob(val sha256: String, val bytes: Long) {
    init { hash(sha256); require(bytes > 0) }
    val url get() = "/v1/o/$sha256.pmtiles"
}
data class JsonRef(val url: String, val blob: Blob)
data class LayerRef(val id: String, val json: JsonRef)
data class Release(
    val id: String, val published: String, val retained: List<String>, val layers: List<LayerRef>,
    val datasets: List<DatasetRef> = emptyList(),
) {
    companion object {
        fun parse(bytes: ByteArray): Release {
            val o = json(bytes, JSON_LIMIT)
            require(o.n("schemaVersion") == 1L)
            val id = identity(o.s("release"))
            val published = o.s("published")
            require(TIMESTAMP.matches(published))
            require(validDate(published.take(10)) && published.substring(11, 13).toInt() in 0..23 && published.substring(14, 16).toInt() in 0..59 && published.substring(17, 19).toInt() in 0..59)
            val retained = o.a("retained").map { identity(it.jsonPrimitive.content) }
            require(retained.distinct().size == retained.size && id !in retained)
            val layers = o.a("layers").map { e ->
                val r = e.jsonObject; val layer = identity(r.s("id"))
                LayerRef(layer, ref(r, "/v1/r/$id/layers/$layer.json", JSON_LIMIT))
            }
            require(layers.map { it.id }.distinct().size == layers.size)
            val datasets = o["datasets"]?.jsonArray?.map { e ->
                val r = e.jsonObject; val dataset = identity(r.s("id"))
                DatasetRef(dataset, ref(r, "/v1/r/$id/datasets/$dataset.json", JSON_LIMIT))
            }.orEmpty()
            require(datasets.map { it.id }.distinct().size == datasets.size)
            return Release(id, published, retained, layers, datasets)
        }
    }
}
data class Bounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    init {
        require(listOf(west, south, east, north).all { it.isFinite() })
        require(west >= -180 && east <= 180 && west < east && south >= -90 && north <= 90 && south < north)
    }
}
data class Archive(val blob: Blob, val minZoom: Int, val maxZoom: Int)
data class Layer(
    val release: String, val id: String, val name: String, val tiles: List<String>,
    val minZoom: Int, val maxZoom: Int, val bounds: Bounds, val attribution: String,
    val kind: String, val format: String, val compression: String, val tileSize: Int,
    val cellZoom: Int, val overview: Archive?, val index: JsonRef, val count: Int,
    val sourceIds: Set<String>, val original: JsonObject,
) {
    companion object {
        fun parse(bytes: ByteArray, release: String, id: String): Layer {
            identity(release); identity(id)
            val o = json(bytes, JSON_LIMIT); require(o.s("tilejson") == "3.0.0")
            val b = o.getValue("bushline").jsonObject
            val min = zoom(o.n("minzoom")); val max = zoom(o.n("maxzoom")); require(min <= max)
            val cell = zoom(b.n("cellZoom")); require(cell >= min)
            val kind = b.s("kind"); val format = b.s("format"); val compression = b.s("tileCompression")
            require(kind in setOf("raster", "vector"))
            require(if (kind == "vector") format == "mvt" else format in setOf("avif", "webp", "png"))
            require(compression == "none" || (format == "mvt" && compression == "gzip"))
            if (kind == "vector") {
                require(o.a("vector_layers").isNotEmpty())
                val schema = b.getValue("schema").jsonObject
                require(schema.s("name").isNotBlank() && schema.s("version").isNotBlank())
            }
            val size = b.n("tileSize").also { require(it in 1..Int.MAX_VALUE) }.toInt()
            val tiles = o.a("tiles").map { it.jsonPrimitive.also { v -> require(v.isString) }.content }
            require(tiles.isNotEmpty() && tiles.all { it == "/v1/r/$release/t/$id/{z}/{x}/{y}" })
            val bounds = o.a("bounds").map { it.jsonPrimitive.also { v -> require(!v.isString) }.double }
            require(bounds.size == 4)
            val overview = b["overview"]?.jsonObject?.let { archive(it) }
            require(overview == null || cell > min && overview.minZoom >= min && overview.maxZoom < cell && overview.maxZoom <= max)
            val index = b.getValue("cells").jsonObject
            val ids = sources(b.a("sources"))
            return Layer(release, id, o.s("name"), tiles, min, max, Bounds(bounds[0], bounds[1], bounds[2], bounds[3]),
                o.s("attribution"), kind, format, compression, size, cell, overview,
                ref(index, "/v1/r/$release/layers/$id/cells.json", INDEX_LIMIT),
                index.n("count").also { require(it in 0..Int.MAX_VALUE) }.toInt(), ids, o)
        }
    }
}
data class Cell(val x: Int, val y: Int, val archive: Archive, val sourceIds: List<String>)
data class CellIndex(val layer: Layer, val cells: List<Cell>) {
    /** The indexed column and row order is checked once by [parse]. */
    fun cellAt(x: Int, y: Int): Cell? {
        var lo = 0
        var hi = cells.lastIndex
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            val cell = cells[m]
            when {
                cell.x < x || cell.x == x && cell.y < y -> lo = m + 1
                cell.x == x && cell.y == y -> return cell
                else -> hi = m - 1
            }
        }
        return null
    }

    companion object {
        fun parse(bytes: ByteArray, layer: Layer): CellIndex {
            require(bytes.size in 1..INDEX_LIMIT)
            val cells = PublishedCells(bytes).read(layer)
                ?: general(bytes.decodeToString(throwOnInvalidSequence = true), layer)
            require(cells.size == layer.count)
            val limit = 1 shl layer.cellZoom
            var previous: Cell? = null
            for (cell in cells) {
                require(cell.x in 0 until limit && cell.y in 0 until limit)
                val a = cell.archive
                require(a.minZoom in layer.cellZoom..a.maxZoom && a.maxZoom <= layer.maxZoom)
                val prev = previous
                require(prev == null || prev.x < cell.x || prev.x == cell.x && prev.y < cell.y)
                val ids = cell.sourceIds
                if (ids !== prev?.sourceIds) {
                    require(ids.all { it in layer.sourceIds })
                    require(ids.size < 2 || ids.toSet().size == ids.size)
                }
                previous = cell
            }
            return CellIndex(layer, cells)
        }

        private fun general(text: String, layer: Layer): List<Cell> {
            val o = jsonText(text)
            require(o.n("schemaVersion") == 1L && o.s("release") == layer.release && o.s("layer") == layer.id)
            require(o.n("cellZoom") == layer.cellZoom.toLong())
            return o.a("cells").map {
                val c = it.jsonObject
                val x = c.n("x"); val y = c.n("y")
                require(x in 0..Int.MAX_VALUE && y in 0..Int.MAX_VALUE)
                val sources = c.a("sourceIds").map { v -> v.jsonPrimitive.also { p -> require(p.isString) }.content }
                Cell(x.toInt(), y.toInt(), archive(c), sources)
            }
        }
    }
}
internal fun json(bytes: ByteArray, limit: Int): JsonObject {
    require(bytes.size in 1..limit)
    return jsonText(bytes.decodeToString(throwOnInvalidSequence = true))
}
private fun jsonText(text: String): JsonObject {
    var depth = 0; var quoted = false; var escaped = false
    text.forEach { c ->
        if (quoted) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false }
        else when (c) { '"' -> quoted = true; '{', '[' -> { depth++; require(depth <= 64) }; '}', ']' -> depth-- }
    }
    return Json.parseToJsonElement(text).jsonObject
}
internal fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.also { require(it.isString) }.content
internal fun JsonObject.n(k: String) = getValue(k).jsonPrimitive.also { require(!it.isString) }.long
internal fun JsonObject.a(k: String) = getValue(k).jsonArray
private fun zoom(n: Long) = n.also { require(it in 0..26) }.toInt()
private fun blob(o: JsonObject) = Blob(o.s("sha256"), o.n("bytes"))
private fun archive(o: JsonObject): Archive {
    val min = zoom(o.n("minzoom")); val max = zoom(o.n("maxzoom")); require(min <= max)
    return Archive(blob(o), min, max)
}
/** Validates provenance records shared by layers and datasets; returns their unique IDs. */
internal fun sources(list: JsonArray): Set<String> {
    val sources = list.map { it.jsonObject }
    val ids = sources.map { it.s("id") }
    require(ids.distinct().size == ids.size)
    sources.forEach { s ->
        require(s.s("title").isNotBlank() && s.s("licence").isNotBlank() && s.s("licenceUrl").startsWith("https://"))
        s.a("licensors").forEach { require(it.jsonPrimitive.isString) }
        s.a("producers").forEach { require(it.jsonPrimitive.isString) }
        val start = s["captureStart"]?.jsonPrimitive?.content
        val end = s["captureEnd"]?.jsonPrimitive?.content
        start?.let { require(validDate(it)) }; end?.let { require(validDate(it)) }
        require(start == null || end == null || start <= end)
        s["resolutionMetres"]?.jsonPrimitive?.let { require(!it.isString && it.double.isFinite() && it.double > 0) }
    }
    return ids.toSet()
}
private fun ref(o: JsonObject, url: String, limit: Int): JsonRef {
    require(o.s("url") == url)
    return JsonRef(url, blob(o).also { require(it.bytes <= limit) })
}

internal fun validDate(s: String): Boolean {
    if (!DATE.matches(s)) return false
    val year = s.take(4).toInt(); val month = s.substring(5, 7).toInt(); val day = s.takeLast(2).toInt()
    if (month !in 1..12) return false
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val days = listOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    return day in 1..days[month - 1]
}
