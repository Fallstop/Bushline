package nz.bushline.app.imagery

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import nz.bushline.app.pack.PackCoverage
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.pack.PackComponent

/** A z18 tile whose decoded alpha must match exactly before this device is trusted to draw the pack. */
data class DecodeProbe(
    val z: Int, val x: Long, val y: Long, val sha256: String, val bytes: Long,
    val width: Int, val height: Int, val opaquePixels: Int, val alphaSha256: String,
)

/** A flat patch of known decoded colour, for checking what the renderer actually drew. */
data class ColourCheck(val name: String, val lon: Double, val lat: Double, val rgb: List<Int>)

/**
 * The committed data/native-imagery/manifest.json, reduced to what the app needs. Source dates,
 * native resolution and the projection note are kept so the UI never has to invent them.
 */
data class ImageryManifest(
    val packId: String,
    val revision: String,
    val label: String,
    val component: PackComponent,
    val tileType: String,
    val tileCompression: String,
    val styleTileSize: Int,
    val bounds: BoundingBox,
    val sourceTitle: String,
    val sourceKind: String,
    val sourceResolutionMetres: Double,
    val captureNz: String,
    val licence: String,
    val maxZoomGroundMetresPerPx: Double,
    val datumNote: String,
    val coverage: PackCoverage,
    val coverageAreaKm2: Double,
    val attribution: String,
    val probe: DecodeProbe,
    val colourChecks: List<ColourCheck>,
) {
    val sha256 get() = component.sha256
    val minZoom get() = component.minZoom ?: 0
    val maxZoom get() = component.maxZoom ?: 0

    companion object {
        const val COMPONENT = "imagery"
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): ImageryManifest {
            val root = json.parseToJsonElement(text).jsonObject
            require(root.int("manifestVersion") == 1) { "unsupported imagery manifest version" }
            val o = root.obj("object")
            val src = root.obj("source")
            val proj = root.obj("projection")
            val cov = root.obj("coverage")
            val bbox = o["bbox"]!!.jsonArray.map { it.jsonPrimitive.double }
            val p = root.obj("probe")
            val coverageJson = """{"components":[{"id":"$COMPONENT","coverage":{"validCoverage":${cov["validCoverage"]}}}]}"""
            val coverage = PackCoverage.parse(coverageJson)
            require(coverage.isKnown(COMPONENT)) { "imagery coverage polygon is missing or malformed" }
            val lat = (bbox[1] + bbox[3]) / 2
            return ImageryManifest(
                packId = root.str("packId"), revision = root.str("revision"), label = root.str("label"),
                component = PackComponent(
                    id = COMPONENT, localPath = o.str("localPath"), bytes = o["bytes"]!!.jsonPrimitive.long,
                    sha256 = o.str("sha256").also { require(Regex("[0-9a-f]{64}").matches(it)) { "bad imagery sha256" } },
                    format = o.str("format"), codec = o.str("tileType"), minZoom = o.int("minZoom"), maxZoom = o.int("maxZoom"),
                    tileSize = o.int("tileSizePx"),
                ),
                tileType = o.str("tileType"), tileCompression = o.str("tileCompression"), styleTileSize = o.int("styleTileSize"),
                bounds = BoundingBox(bbox[0], bbox[1], bbox[2], bbox[3]),
                sourceTitle = src.str("title"), sourceKind = src.str("kind"),
                sourceResolutionMetres = src["resolutionMetres"]!!.jsonPrimitive.double, captureNz = src.str("captureNz"),
                licence = src.str("license"),
                maxZoomGroundMetresPerPx = proj["z18GroundMetresPerPx"]!!.jsonPrimitive.double, datumNote = proj.str("datum"),
                coverage = coverage,
                // Stored in Web Mercator square metres; scale by cos² of the mid-latitude for ground area.
                coverageAreaKm2 = cov["areaSquareMetresMercator"]!!.jsonPrimitive.double *
                    Math.cos(Math.toRadians(lat)).let { it * it } / 1e6,
                attribution = root.str("attribution"),
                probe = DecodeProbe(
                    p.int("z"), p["x"]!!.jsonPrimitive.long, p["y"]!!.jsonPrimitive.long, p.str("sha256"), p["bytes"]!!.jsonPrimitive.long,
                    p.int("width"), p.int("height"), p.int("opaquePixels"), p.str("alphaSha256"),
                ),
                colourChecks = root["colourChecks"]?.jsonArray?.map { el ->
                    val c = el.jsonObject
                    ColourCheck(c.str("name"), c["lon"]!!.jsonPrimitive.double, c["lat"]!!.jsonPrimitive.double,
                        c["rgb"]!!.jsonArray.map { it.jsonPrimitive.int })
                }.orEmpty(),
            )
        }

        private fun JsonObject.obj(k: String) = this[k]?.jsonObject ?: error("imagery manifest has no $k")
        private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull ?: error("imagery manifest has no $k")
        private fun JsonObject.int(k: String) = this[k]?.jsonPrimitive?.int ?: error("imagery manifest has no $k")
    }
}
