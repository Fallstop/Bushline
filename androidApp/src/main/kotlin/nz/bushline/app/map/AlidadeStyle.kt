package nz.bushline.app.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import nz.bushline.app.imagery.ImageryManifest
import nz.bushline.app.pack.PackCoverage
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.PositionFix
import java.io.File
import kotlin.math.cos

/** Fills the offline style template (assets/style/alidade.json) with installed local paths. */
object AlidadeStyle {
    const val TEMPLATE_ASSET = "style/alidade.json"
    val SELECTED_TRACK_LAYERS = listOf("doc-track-selected-casing", "doc-track-selected")
    val TAPPABLE_LAYERS = arrayOf("doc-hut", "doc-hut-label", "doc-track", "doc-track-casing", "doc-track-label")
    const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

    /** [coverageGeoJson] comes from the pack's authoritative coverage polygons, see PackCoverage.maskGeoJson. */
    fun build(template: String, vector: File, topo: File, tracksGeoJson: String, hutsGeoJson: String, coverageGeoJson: String): String =
        template
            .replace("{{VECTOR_URL}}", pmtiles(vector))
            .replace("{{TOPO_URL}}", pmtiles(topo))
            .replace("\"{{COVERAGE}}\"", coverageGeoJson)
            .replace("\"{{DOC_TRACKS}}\"", tracksGeoJson)
            .replace("\"{{DOC_HUTS}}\"", hutsGeoJson)
            .also { check("{{" !in it) { "Unfilled style placeholder" } }
            .also { s -> networkReferences(s).let { check(it.isEmpty()) { "Style would reach the network: $it" } } }

    fun pmtiles(file: File) = "pmtiles://file://${file.absolutePath}"

    /**
     * Every place a style can make MapLibre fetch something: glyphs, sprite, source url/tiles and
     * string data. Feature properties are ignored, since DOC records may carry web links as text.
     */
    fun networkReferences(style: String): List<String> {
        val root = Json.parseToJsonElement(style).jsonObject
        val refs = mutableListOf<String>()
        (root["glyphs"] as? JsonPrimitive)?.content?.let(refs::add)
        root["sprite"]?.let { refs += it.toString() }
        (root["sources"] as? JsonObject)?.values?.forEach { src ->
            val o = src.jsonObject
            (o["url"] as? JsonPrimitive)?.content?.let(refs::add)
            (o["tiles"] as? JsonArray)?.forEach { refs += (it as JsonPrimitive).content }
            (o["data"] as? JsonPrimitive)?.content?.let(refs::add)
        }
        return refs.filter { r -> !(r.startsWith("pmtiles://file://") || r.startsWith("asset://") || r.startsWith("file://")) }
    }

    const val IMAGERY_SOURCE = "imagery"
    const val IMAGERY_LAYER = "imagery-raster"
    /** Imagery sits where Topo50 does: over vector fills, under the coverage mask, DOC data and labels. */
    const val IMAGERY_BELOW = "topo-raster"

    /** Coverage is drawn for the component the basemap actually shows. */
    fun coverageComponent(basemap: Basemap) = when (basemap) {
        Basemap.Topo -> "topo"
        Basemap.Vector -> "vector"
        Basemap.Aerial -> ImageryManifest.COMPONENT
    }

    /** The coverage the shown basemap is judged by: aerial imagery has its own, much smaller footprint. */
    fun shownCoverage(basemap: Basemap, pack: PackCoverage, imagery: ImageryManifest?): PackCoverage =
        if (basemap == Basemap.Aerial) imagery?.coverage ?: PackCoverage.EMPTY else pack

    /** z18 imagery is first used at display zoom 16.5; one more level lets 0.25 m detail be inspected. */
    fun maxZoom(basemap: Basemap) = if (basemap == Basemap.Aerial) 17.5 else 16.5

    /** Raster tile URL for a locally installed archive; anything else is refused like a networked style. */
    fun localRasterUrl(file: File): String = pmtiles(file).also { check(file.isAbsolute && file.isFile) { "Imagery is not a local file" } }

    /** Vector fills stay on as context outside raster coverage; vector labels would clash with Topo's own. */
    fun isVisible(layerId: String, basemap: Basemap, overlays: Overlays): Boolean = when {
        layerId.startsWith("topo-") -> basemap == Basemap.Topo
        layerId.startsWith("imagery-") -> basemap == Basemap.Aerial
        layerId.startsWith("vec-") && layerId.endsWith("-label") -> basemap != Basemap.Topo
        layerId.startsWith("doc-track") -> overlays.docTracks
        layerId.startsWith("doc-hut") -> overlays.huts
        // Shading outside coverage is retired: offline coverage is shown where downloads are chosen.
        layerId.startsWith("coverage-") -> false
        else -> true
    }

    fun lineGeoJson(points: List<LatLon>): String =
        if (points.size < 2) EMPTY
        else """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":""" +
            points.joinToString(",", "[", "]") { "[${it.lon},${it.lat}]" } + "}}]}"

    /**
     * The position dot and its 68% accuracy circle. r0 is the circle radius in style pixels at zoom 0
     * (512 px world), which the template's exponential zoom ramp scales; unknown accuracy draws no circle.
     */
    fun positionGeoJson(fix: PositionFix?, fresh: Boolean): String {
        fix ?: return EMPTY
        val metresPerPixelZ0 = 40_075_016.686 * cos(Math.toRadians(fix.latitude)) / 512
        val r0 = (fix.horizontalAccuracyMetres ?: 0.0) / metresPerPixelZ0
        return """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"r0":$r0,"fresh":$fresh},""" +
            """"geometry":{"type":"Point","coordinates":[${fix.longitude},${fix.latitude}]}}]}"""
    }

    fun pointGeoJson(p: LatLon): String =
        """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[${p.lon},${p.lat}]}}]}"""
}
