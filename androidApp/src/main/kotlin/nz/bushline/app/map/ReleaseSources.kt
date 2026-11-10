package nz.bushline.app.map

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Layer
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.roundToInt

/** One `bushline.sources[]` entry of a release layer, as the credits and Layers pages show it. */
data class SourceInfo(
    val id: String,
    val title: String,
    val licensors: List<String>,
    val producers: List<String>,
    val licence: String,
    val licenceUrl: String,
    val attribution: String? = null,
    val captureStart: String? = null,
    val captureEnd: String? = null,
    val resolutionMetres: Double? = null,
    val edition: String? = null,
    val sourceDate: String? = null,
    val changes: String? = null,
)

/** Reads source provenance out of verified layer metadata and finds which sources draw the current view. */
object ReleaseSources {
    /**
     * Keyed by what the layer is, not the object: every refresh decodes new Layer objects for the same
     * metadata. Only the latest release's layers are kept.
     */
    private data class Prepared(val sources: List<SourceInfo>, var coverage: CellCoverage? = null)
    private val parsed = LinkedHashMap<String, Prepared>(16, 0.75f, true)

    @Synchronized private fun prepared(layer: Layer): Prepared {
        val key = "${layer.release}/${layer.id}/${layer.index.blob.sha256}"
        parsed[key]?.let { return it }
        parsed.keys.removeAll { !it.startsWith(layer.release + "/") }
        if (parsed.size >= 16) parsed.remove(parsed.keys.first())
        return Prepared(parse(layer)).also { parsed[key] = it }
    }

    fun of(layer: Layer): List<SourceInfo> = prepared(layer).sources

    @Synchronized private fun coverage(index: CellIndex): CellCoverage = prepared(index.layer).let { entry ->
        entry.coverage ?: CellCoverage(index).also { entry.coverage = it }
    }

    /** Called with style preparation off Main; early callers can still prepare a missing layer on demand. */
    fun prepare(release: VerifiedRelease?) { release?.indices?.forEach { coverage(it) } }

    fun areaKm2(index: CellIndex): Double = coverage(index).areaKm2

    private fun parse(layer: Layer): List<SourceInfo> {
        val array = (layer.original["bushline"] as? JsonObject)?.get("sources") as? JsonArray ?: return emptyList()
        return array.mapNotNull { it as? JsonObject }.map { s ->
            fun str(k: String) = (s[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun list(k: String) = (s[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            SourceInfo(
                id = str("id").orEmpty(), title = str("title").orEmpty(), licensors = list("licensors"), producers = list("producers"),
                licence = str("licence").orEmpty(), licenceUrl = str("licenceUrl").orEmpty(), attribution = str("attribution"),
                captureStart = str("captureStart"), captureEnd = str("captureEnd"),
                resolutionMetres = (s["resolutionMetres"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull,
                edition = str("edition"), sourceDate = str("sourceDate") ?: str("buildDate"),
                changes = str("modifications") ?: str("changes"),
            )
        }
    }

    /**
     * MapLibre draws a raster source once the rounded display zoom reaches its minzoom (512 px
     * tiles need no offset) and keeps over-zooming its finest tiles beyond maxzoom.
     */
    fun drawnAt(layer: Layer, zoom: Double): Boolean =
        if (layer.kind == "raster") zoom.roundToInt() >= layer.minZoom else zoom >= layer.minZoom

    /** Sources of the cells that intersect [view]; null when the layer draws nothing at [zoom]. */
    fun inView(index: CellIndex, view: BoundingBox, zoom: Double): List<SourceInfo>? {
        if (!drawnAt(index.layer, zoom)) return null
        val ids = coverage(index).sourceIds(view)
        return of(index.layer).filter { it.id in ids }
    }

    fun cellsInView(index: CellIndex, view: BoundingBox) = coverage(index).count(view)

    fun cellBounds(z: Int, x: Int, y: Int): BoundingBox {
        val n = (1 shl z).toDouble()
        fun lat(row: Int) = atan(kotlin.math.sinh(PI * (1 - 2 * row / n))) * 180 / PI
        return BoundingBox(x / n * 360 - 180, lat(y + 1), (x + 1) / n * 360 - 180, lat(y))
    }

    /** Area of one Web Mercator tile on a sphere of the WGS84 authalic radius, in km². */
    fun cellAreaKm2(z: Int, y: Int): Double {
        val n = (1 shl z).toDouble()
        fun latRad(row: Int) = 2 * atan(exp(PI * (1 - 2 * row / n))) - PI / 2
        val r = 6371.007
        return r * r * (2 * PI / n) * (kotlin.math.sin(latRad(y)) - kotlin.math.sin(latRad(y + 1)))
    }
}
