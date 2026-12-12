package nz.bushline.shared.doc

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

/** One DOC track asset. Parts stay independent: the source does not promise they connect. */
data class DocTrack(
    val id: String,
    /** DOC FlocID; style filters match on this property. */
    val assetId: String,
    val name: String,
    val parts: List<List<LatLon>>,
    val characteristics: Map<String, List<String?>>,
    val qualityNote: String?,
    val clipped: Boolean,
) {
    val lengthMeters: Double by lazy { Polyline.partsLength(parts) }
    val bounds: BoundingBox? by lazy { BoundingBox.around(parts.asSequence().flatten().asIterable()) }
    val category: String? get() = first("WEB_CATEGORY_TRACK")
    val userStatus: String? get() = first("USER_STATUS")

    /** DOC marks script-generated geometry; it must not be presented as surveyed. */
    val isDefaultGeometry: Boolean get() = qualityNote?.contains("default geometry", ignoreCase = true) == true

    fun first(name: String): String? = characteristics[name]?.firstOrNull { it != null }
}

/** A DOC hut or campsite: a named point with a DOC kind and characteristics. */
data class DocHut(
    val id: String,
    val assetId: String,
    val name: String,
    val position: LatLon,
    val kind: String?,
    val characteristics: Map<String, List<String?>>,
) {
    val bunks: String? get() = first("WEB_HUT_BUNKS")
    val facilities: List<String> get() = characteristics["WEB_FACILITIES_HUT"].orEmpty().filterNotNull()
    val userStatus: String? get() = first("USER_STATUS")

    fun first(name: String): String? = characteristics[name]?.firstOrNull { it != null }
}

/** Reads DOC's GeoJSON files as UTF-8 bytes, a feature at a time ([JsonBytes]); the String forms are for tests. */
object DocFeatures {
    fun parseTracks(text: String): List<DocTrack> = parseTracks(text.encodeToByteArray())

    fun parseTracks(bytes: ByteArray): List<DocTrack> {
        val r = JsonBytes(bytes)
        return features(r).mapNotNull { f ->
            val props = f.props ?: return@mapNotNull null
            val geometry = f.geometry ?: return@mapNotNull null
            val parts = when (geometry.type) {
                "LineString" -> listOf(r.at(geometry) { line() })
                "MultiLineString" -> r.at(geometry) { buildList { array { add(line()) } } }
                else -> return@mapNotNull null
            }.filter { it.size >= 2 }
            if (parts.isEmpty()) return@mapNotNull null
            val assetId = props.assetId ?: f.id?.removePrefix("doc:") ?: return@mapNotNull null
            DocTrack(
                id = f.id ?: "doc:$assetId",
                assetId = assetId,
                name = props.name ?: "Unnamed track",
                parts = parts,
                characteristics = props.characteristics,
                qualityNote = props.quality,
                clipped = props.clipped,
            )
        }.sortedBy { it.name.lowercase() }
    }

    fun parseHuts(text: String): List<DocHut> = parseHuts(text.encodeToByteArray())

    fun parseHuts(bytes: ByteArray): List<DocHut> = points(bytes, "Unnamed hut")

    fun parseCampsites(text: String): List<DocHut> = parseCampsites(text.encodeToByteArray())

    /** Campsites share the hut shape; their characteristics use the WEB_*_CAMP names. */
    fun parseCampsites(bytes: ByteArray): List<DocHut> = points(bytes, "Unnamed campsite")

    private fun points(bytes: ByteArray, unnamed: String): List<DocHut> {
        val r = JsonBytes(bytes)
        return features(r).mapNotNull { f ->
            val props = f.props ?: return@mapNotNull null
            val geometry = f.geometry ?: return@mapNotNull null
            if (geometry.type != "Point") return@mapNotNull null
            val assetId = props.assetId ?: f.id?.removePrefix("doc:") ?: return@mapNotNull null
            DocHut(
                id = f.id ?: "doc:$assetId",
                assetId = assetId,
                name = props.name ?: unnamed,
                position = r.at(geometry) { point() },
                kind = props.kind,
                characteristics = props.characteristics,
            )
        }
    }

    /** A geometry's type and where its coordinates start: they are read once the type is known, whichever came first. */
    private class Geometry { var type: String? = null; var coordinates = -1 }

    private class Props {
        var assetId: String? = null
        var name: String? = null
        var characteristics: Map<String, List<String?>> = emptyMap()
        var quality: String? = null
        var clipped = false
        var kind: String? = null
    }

    private class Feature { var id: String? = null; var geometry: Geometry? = null; var props: Props? = null }

    /** As a JSON tree would give them: a key that is repeated keeps its last value. */
    private fun features(r: JsonBytes): List<Feature> {
        val out = ArrayList<Feature>()
        r.obj { key -> if (key == "features") { out.clear(); r.array { out += feature(r) } } else r.skip() }
        if (r.peek() != -1) r.fail("text after the collection")
        return out
    }

    private fun feature(r: JsonBytes) = Feature().also { f ->
        r.obj { key ->
            when (key) {
                "id" -> f.id = r.textOrSkip()
                "geometry" -> f.geometry = if (r.peek() == 'n'.code) { r.skip(); null } else Geometry().also { g ->
                    r.obj { k ->
                        when (k) {
                            "type" -> g.type = r.textOrSkip()
                            "coordinates" -> { r.peek(); g.coordinates = r.i; r.skip() }
                            else -> r.skip()
                        }
                    }
                }
                "properties" -> f.props = Props().also { p ->
                    r.obj { k ->
                        when (k) {
                            "assetId" -> p.assetId = r.textOrSkip()
                            "name" -> p.name = r.textOrSkip()
                            "characteristics" -> p.characteristics = characteristics(r)
                            "quality" -> p.quality = member(r, "DataCaptureAccuracyStr")
                            "clipped" -> p.clipped = r.text().equals("true", ignoreCase = true)
                            "rawProperties" -> p.kind = member(r, "SubObjectType")
                            else -> r.skip()
                        }
                    }
                }
                else -> r.skip()
            }
        }
    }

    /** Reads at a geometry's coordinates, then returns to where the reader was. */
    private inline fun <T> JsonBytes.at(geometry: Geometry, read: JsonBytes.() -> T): T {
        if (geometry.coordinates < 0) fail("geometry has no coordinates")
        val back = i
        i = geometry.coordinates
        return read().also { i = back }
    }

    private fun JsonBytes.point(): LatLon {
        expect('[')
        val lon = number()
        expect(',')
        val lat = number()
        var ele: Double? = null
        if (take(',')) { ele = number(); while (take(',')) skip() }
        expect(']')
        return LatLon(lat = lat, lon = lon, ele = ele)
    }

    private fun JsonBytes.line(): List<LatLon> = buildList { array { add(point()) } }

    /** One value per name, or the list DOC gives; anything but an object reads as no characteristics. */
    private fun characteristics(r: JsonBytes): Map<String, List<String?>> {
        if (r.peek() != '{'.code) { r.skip(); return emptyMap() }
        val out = LinkedHashMap<String, List<String?>>()
        r.obj { name -> out[name] = if (r.peek() == '['.code) buildList { r.array { add(r.text()) } } else listOf(r.text()) }
        return out
    }

    /** The text of one member of the object here, if this is an object and it has one. */
    private fun member(r: JsonBytes, name: String): String? {
        if (r.peek() != '{'.code) { r.skip(); return null }
        var found: String? = null
        r.obj { key -> if (key == name) found = r.textOrSkip() else r.skip() }
        return found
    }
}
