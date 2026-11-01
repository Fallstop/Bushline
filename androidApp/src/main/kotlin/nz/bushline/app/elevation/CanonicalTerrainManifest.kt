package nz.bushline.app.elevation

import kotlinx.serialization.json.*
import nz.bushline.shared.elevationpolicy.AnchorageTerrain as Canonical
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal object CanonicalTerrainManifest {
    const val MAX_BYTES = 65_536
    private fun bad(): Nothing = reject(ElevationLoadException.Reason.MANIFEST)

    fun validate(bytes: ByteArray) {
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        preflight(text)
        val root = Json.parseToJsonElement(text).jsonObject
        fun eq(obj: JsonObject, key: String, expected: String) {
            if (obj[key] != JsonPrimitive(expected)) bad()
        }
        fun number(obj: JsonObject, key: String, expected: Number) {
            val value = obj[key] as? JsonPrimitive ?: bad()
            if (value.isString || value.doubleOrNull != expected.toDouble()) bad()
        }
        fun bounds(element: JsonElement?) {
            if (element != JsonArray(listOf(173.0, -41.02, 173.1, -40.92).map(::JsonPrimitive))) {
                val array = element as? JsonArray ?: bad()
                if (array.size != 4) bad()
                array.zip(listOf(173.0, -41.02, 173.1, -40.92)).forEach { (v, expected) ->
                    if (v !is JsonPrimitive || v.isString || v.doubleOrNull != expected) bad()
                }
            }
        }
        number(root, "schemaVersion", 1)
        eq(root, "fixtureId", Canonical.REVISION)
        if (root["synthetic"] != JsonPrimitive(false)) bad()
        bounds(root["requestedBounds"])
        val defaults = root.getValue("defaults").jsonArray.map { it.jsonPrimitive.content }
        if (defaults.count { it == Canonical.GRID_ID } != 1 ||
            defaults.any { (it.startsWith("nzvd") || it.startsWith("nzgd")) && it != Canonical.GRID_ID }) bad()
        val grids = root.getValue("grids").jsonArray.map { it.jsonObject }
        if (grids.map { it.getValue("id").jsonPrimitive.content }.distinct().size != grids.size) bad()
        val grid = grids.singleOrNull { it["id"] == JsonPrimitive(Canonical.GRID_ID) } ?: bad()
        if (grid.keys != setOf("id", "horizontalCrs", "verticalCrs", "encoding", "byteOrder", "compression",
                "width", "heightRows", "decodedHeightBytes", "decodedMaskBytes", "validPosts", "scaleMetres",
                "height", "validity", "quantizationMaxAbsMetres", "quantizationRmseMetres")) bad()
        mapOf("horizontalCrs" to "EPSG:4167", "verticalCrs" to "EPSG:7839", "encoding" to "<i2",
            "byteOrder" to "little", "compression" to "gzip").forEach { (key, value) -> eq(grid, key, value) }
        mapOf("width" to 501, "heightRows" to 501, "decodedHeightBytes" to Canonical.DECODED_HEIGHT_BYTES,
            "decodedMaskBytes" to Canonical.DECODED_MASK_BYTES, "validPosts" to Canonical.VALID_POSTS,
            "scaleMetres" to 0.1).forEach { (key, value) -> number(grid, key, value) }
        fun artifact(key: String, hash: String, size: Int, suffix: String) {
            val obj = grid.getValue(key).jsonObject
            eq(obj, "sha256", hash)
            number(obj, "bytes", size)
            // Accept the original manifest spelling, but never pass this path to a resolver.
            eq(obj, "localPath", "data/anchorage-terrain/objects/$hash.$suffix")
        }
        artifact("height", Canonical.HEIGHT_HASH, Canonical.HEIGHT_BYTES, "bin.gz")
        artifact("validity", Canonical.MASK_HASH, Canonical.MASK_BYTES, "valid.gz")
        val contract = root.getValue("heightContract").jsonObject
        bounds(contract["bounds"])
        mapOf(
            "horizontalCrs" to "EPSG:4167 NZGD2000 geographic, longitude/latitude degrees",
            "profileVerticalCrs" to "EPSG:7839 NZVD2016, metres",
            "layout" to "row-major", "columnOrder" to "west-to-east", "rowOrder" to "south-to-north",
            "samplePositions" to "posts on bounds, inclusive both ends",
            "coordinates" to "lon=west+col*(east-west)/(width-1); lat=south+row*(north-south)/(heightRows-1)",
            "heightEncoding" to "gzip compressed signed little-endian integers times scaleMetres; float variants IEEE754",
            "validityEncoding" to "gzip compressed packed bits, least significant bit first; row-major; zero padding",
            "interpolation" to "bilinear only when every positive-weight post is valid; outside bounds returns missing",
            "nodata" to "mask bit 0; numeric storage 0 is a placeholder, NEVER sea level or a valid sample",
            "sampling" to "nearest native 1m source pixel at each post; no smoothing, no void filling",
            "validity" to "Native nodata dilated by resolution-specific support radius, including source edges. Conservative undercoverage permits interpolation without bridging native holes.",
        ).forEach { (key, value) -> eq(contract, key, value) }
        val attribution = root.getValue("attribution").jsonObject
        eq(attribution, "dem", Canonical.ATTRIBUTION)
        eq(attribution, "changes", Canonical.CHANGES)
        eq(attribution, "licenceUrl", Canonical.LICENCE)
    }

    /** Bound parser recursion and reject ambiguous duplicate keys, including escaped spellings. */
    private fun preflight(text: String) {
        val objects = mutableListOf<MutableSet<String>?>()
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '{', '[' -> {
                    if (objects.size >= 16) bad()
                    objects.add(if (text[i] == '{') mutableSetOf() else null)
                }
                '}', ']' -> { if (objects.isEmpty()) bad(); objects.removeAt(objects.lastIndex) }
                '"' -> {
                    val start = i++
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\') i++
                        i++
                    }
                    if (i >= text.length || i - start > 4096) bad()
                    var after = i + 1
                    while (after < text.length && text[after].isWhitespace()) after++
                    if (after < text.length && text[after] == ':') {
                        val keys = objects.lastOrNull() ?: bad()
                        val key = Json.parseToJsonElement(text.substring(start, i + 1)).jsonPrimitive.content
                        if (!keys.add(key)) bad()
                    }
                }
            }
            i++
        }
        if (objects.isNotEmpty()) bad()
    }
}
