package nz.bushline.shared.doc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val bounds: BoundingBox? by lazy { BoundingBox.around(parts.flatten()) }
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

object DocFeatures {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseTracks(text: String): List<DocTrack> = features(text).mapNotNull { f ->
        val props = f["properties"]?.jsonObject ?: return@mapNotNull null
        val geometry = f["geometry"]?.takeUnless { it is JsonNull }?.jsonObject ?: return@mapNotNull null
        val parts = when (geometry.string("type")) {
            "LineString" -> listOf(line(geometry["coordinates"]!!.jsonArray))
            "MultiLineString" -> geometry["coordinates"]!!.jsonArray.map { line(it.jsonArray) }
            else -> return@mapNotNull null
        }.filter { it.size >= 2 }
        if (parts.isEmpty()) return@mapNotNull null
        val assetId = props.string("assetId") ?: f.string("id")?.removePrefix("doc:") ?: return@mapNotNull null
        DocTrack(
            id = f.string("id") ?: "doc:$assetId",
            assetId = assetId,
            name = props.string("name") ?: "Unnamed track",
            parts = parts,
            characteristics = characteristics(props["characteristics"]),
            qualityNote = props["quality"]?.jsonObject?.string("DataCaptureAccuracyStr"),
            clipped = props["clipped"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }.sortedBy { it.name.lowercase() }

    fun parseHuts(text: String): List<DocHut> = points(text, "Unnamed hut")

    /** Campsites share the hut shape; their characteristics use the WEB_*_CAMP names. */
    fun parseCampsites(text: String): List<DocHut> = points(text, "Unnamed campsite")

    private fun points(text: String, unnamed: String): List<DocHut> = features(text).mapNotNull { f ->
        val props = f["properties"]?.jsonObject ?: return@mapNotNull null
        val geometry = f["geometry"]?.takeUnless { it is JsonNull }?.jsonObject ?: return@mapNotNull null
        if (geometry.string("type") != "Point") return@mapNotNull null
        val assetId = props.string("assetId") ?: f.string("id")?.removePrefix("doc:") ?: return@mapNotNull null
        DocHut(
            id = f.string("id") ?: "doc:$assetId",
            assetId = assetId,
            name = props.string("name") ?: unnamed,
            position = point(geometry["coordinates"]!!.jsonArray),
            kind = props["rawProperties"]?.jsonObject?.string("SubObjectType"),
            characteristics = characteristics(props["characteristics"]),
        )
    }

    private fun features(text: String): List<JsonObject> =
        json.parseToJsonElement(text).jsonObject["features"]?.jsonArray?.map { it.jsonObject }.orEmpty()

    private fun point(c: JsonArray) = LatLon(lat = c[1].jsonPrimitive.double, lon = c[0].jsonPrimitive.double,
        ele = c.getOrNull(2)?.jsonPrimitive?.double)

    private fun line(c: JsonArray) = c.map { point(it.jsonArray) }

    private fun characteristics(el: JsonElement?): Map<String, List<String?>> =
        (el as? JsonObject)?.mapValues { (_, v) ->
            (v as? JsonArray)?.map { it.jsonPrimitive.contentOrNull } ?: listOf(v.jsonPrimitive.contentOrNull)
        }.orEmpty()

    private fun JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
}
