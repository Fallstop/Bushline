package nz.bushline.app.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import nz.bushline.app.shell.Basemap
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.shell.Overlays
import nz.bushline.app.tileapi.LayerSources
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.SectionDefinition
import java.io.File
import kotlin.math.cos
import kotlin.math.round

/** Builds the map style (assets/style/alidade.json) from a verified tile release and the DOC snapshot. */
object AlidadeStyle {
    const val TEMPLATE_ASSET = "style/alidade.json"
    val SELECTED_TRACK_LAYERS = listOf("doc-track-selected-casing", "doc-track-selected")
    /** Paper under DOC tracks on aerial photos; also the lowest DOC layer, which user rasters go below. */
    const val TRACK_HALO = "doc-track-halo"
    /** MapCamera.hitTest searches a finger-sized box around these, so hairline and dotted tracks still tap. */
    val TRACK_LAYERS = arrayOf("doc-track-overview", "doc-track", "doc-track-tramp", "doc-track-route", "doc-track-label")
    val POINT_LAYERS = arrayOf("doc-hut", "doc-hut-label", "doc-campsite")
    val TAPPABLE_LAYERS = POINT_LAYERS + TRACK_LAYERS
    /** Paper over the OSM tiles that could not be had. */
    const val MISSING_PAPER = "vec-missing"
    const val TENT_IMAGE = "doc-tent"
    const val EMPTY = """{"type":"FeatureCollection","features":[]}"""

    /**
     * Tiles come only from [origin]'s release routes (the HTTP client resolves installed areas
     * first), glyphs from the APK and DOC data from local [docFiles] (source ID to file). A null
     * [release] draws the bundled overview at country scale. Detail needs a release.
     */
    fun build(
        template: String, release: VerifiedRelease?, origin: String, docFiles: Map<String, File> = emptyMap(),
        basemap: Basemap? = null, overlays: Overlays = Overlays(), generation: Int = 0,
    ): String {
        val root = Json.parseToJsonElement(template).jsonObject
        val sources = (root.getValue("sources") as JsonObject).toMutableMap()
        val urls = docFiles.filterValues { it.isAbsolute }.mapValues { fileUrl(it.value) }
        urls.forEach { (id, url) -> sources[id] = JsonObject(sources.getValue(id).jsonObject + ("data" to JsonPrimitive(url))) }
        val withDoc = JsonObject(root + ("sources" to JsonObject(sources))).toString()
        val wired = LayerSources.wireStyle(withDoc, release, origin, generation)
        return (if (basemap == null) wired else withVisibility(wired, basemap, overlays)).also { s ->
            networkReferences(s, origin, urls.values.toSet()).let { check(it.isEmpty()) { "Style would reach outside the release: $it" } }
        }
    }

    /**
     * MapLibre requests tiles for every visible layer as soon as a style loads, so hidden basemaps are
     * hidden in the JSON itself: otherwise each launch in Topo fetched satellite tiles it never drew.
     */
    fun withVisibility(style: String, basemap: Basemap, overlays: Overlays, zoom: Double? = null): String {
        val root = Json.parseToJsonElement(style).jsonObject
        val under = zoom != null && underRaster(rasterFrom(root)[basemap], zoom, false)
        val layers = (root.getValue("layers") as JsonArray).map { l ->
            val o = l.jsonObject
            val id = (o["id"] as JsonPrimitive).content
            val layout = ((o["layout"] as? JsonObject).orEmpty()) + ("visibility" to JsonPrimitive(if (id !in SELECTED_TRACK_LAYERS && isVisible(id, basemap, overlays, under)) "visible" else "none"))
            JsonObject(o + ("layout" to JsonObject(layout)))
        }
        return JsonObject(root + ("layers" to JsonArray(layers))).toString()
    }

    fun fileUrl(file: File) = "file://${file.absolutePath}"

    /**
     * Every place a style can make MapLibre fetch something that is not the release on [origin],
     * a bundled asset or one of the [files] it was given. Feature properties are ignored, since DOC
     * records may carry web links as text.
     */
    fun networkReferences(style: String, origin: String, files: Set<String> = emptySet()): List<String> {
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
        return refs.filterNot { r -> r.startsWith("asset://") || r in files || r.startsWith("$origin/v1/r/") }
    }

    /**
     * How far each basemap zooms before it only magnifies: 512 px z18 aerial is first used at 17.5; OSM
     * vectors stay sharp. Topo is drawn from vectors and stays sharp too, but past 17.5 a screen holds
     * less than a printed centimetre of the sheet.
     */
    fun maxZoom(basemap: Basemap) = when (basemap) { Basemap.Aerial -> 17.5; Basemap.Topo -> 17.5; Basemap.Vector -> 16.5 }

    /**
     * Vector detail an opaque raster basemap covers completely once it draws. MapLibre still parses,
     * uploads and draws every visible layer beneath it, so these are hidden there; land and water stay
     * as the backdrop while raster tiles load and outside their coverage.
     */
    private val UNDER_RASTER = setOf("vec-wood", "vec-scrub", "vec-rock", "vec-sand", "vec-wetland", "vec-settled", "vec-stream",
        "vec-reserve-edge", "vec-building", "vec-ferry", "vec-road-casing", "vec-road", "vec-road-major", "vec-path")

    /**
     * Where vector Topo starts on a phone screen, for a style built before its packs are known: it draws
     * to a fixed ground distance per device pixel, which is about this zoom. TopoLayer.drawsFrom is exact.
     */
    const val TOPO_FROM = 5.5

    /** The display zoom from which each opaque basemap in [style] draws everywhere it has tiles. */
    fun rasterFrom(style: String): Map<Basemap, Double> = rasterFrom(Json.parseToJsonElement(style).jsonObject)

    private fun rasterFrom(root: JsonObject): Map<Basemap, Double> {
        val sources = root["sources"] as? JsonObject ?: return emptyMap()
        // Raster cover rounds zoom + log2(512 / tileSize), so a source first draws half a level below its minzoom.
        fun from(id: String): Double? = (sources[id] as? JsonObject)?.let { s ->
            val min = (s["minzoom"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
            val size = (s["tileSize"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 512.0
            min - 0.5 - kotlin.math.log2(512.0 / size)
        }
        return buildMap {
            put(Basemap.Topo, TOPO_FROM)
            // The satellite base lies under the aerial photos wherever those have gaps.
            (from("satellite") ?: from("imagery"))?.let { put(Basemap.Aerial, it) }
        }
    }

    /**
     * Whether the raster that starts at [from] hides the vector detail at [zoom]. A level of margin, and
     * half of one on the way back, so the vector layers are drawn again before the raster gives out
     * and a pinch around the boundary does not reload them over and over.
     */
    fun underRaster(from: Double?, zoom: Double, was: Boolean): Boolean = from != null && zoom >= from + if (was) 0.5 else 1.0

    /**
     * Vector fills stay on as context outside the basemap's coverage; vector labels would clash with Topo's own.
     * Aerial photos carry their own sunlit shadows, which drawn relief would contradict, and Topo prints its
     * own relief shading. Only photos need the paper halo under DOC tracks: on Topo and OSM it hid the
     * printed linework the thin track sits on. A selected track is drawn even with DOC's lines hidden.
     */
    fun isVisible(layerId: String, basemap: Basemap, overlays: Overlays, underRaster: Boolean = false): Boolean = when {
        layerId in UNDER_RASTER -> basemap == Basemap.Vector || !underRaster
        layerId.startsWith("topo-") -> basemap == Basemap.Topo
        layerId.startsWith("imagery-") -> basemap == Basemap.Aerial
        layerId.startsWith("vec-") && layerId.endsWith("-label") -> basemap != Basemap.Topo
        // Topo lays its own paper, and behind the photos the map stays dark.
        layerId == MISSING_PAPER -> basemap == Basemap.Vector
        layerId.startsWith("relief-vector") -> overlays.hillshade && basemap == Basemap.Vector
        layerId in SELECTED_TRACK_LAYERS -> true
        layerId == TRACK_HALO -> overlays.docTracksOn(basemap) && basemap == Basemap.Aerial
        layerId.startsWith("doc-track") -> overlays.docTracksOn(basemap)
        // LINZ prints hut names. Keep DOC's tap target, and restore its name
        // on the fallback map when the Topo sheet isn't covering the view.
        layerId == "doc-hut-label" -> overlays.huts && (basemap != Basemap.Topo || !underRaster)
        layerId.startsWith("doc-hut") -> overlays.huts
        layerId.startsWith("doc-campsite") -> overlays.campsites
        else -> true
    }

    fun sectionGeoJson(strokes: List<SectionChoice.Stroke>, section: SectionDefinition? = null): String {
        if (strokes.isEmpty() || strokes.first().points.size < 2) return EMPTY
        val start = strokes.first().points.first()
        val end = strokes.last().points.last()
        val loop = nz.bushline.shared.geo.Geodesy.distance(start, end) < 5
        return buildString(360 + strokes.sumOf { 90 + 36 * it.points.size }) {
            append("""{"type":"FeatureCollection","features":[""")
            strokes.forEachIndexed { index, stroke ->
                if (index > 0) append(',')
                append("""{"type":"Feature","properties":{"straight":""").append(stroke.straight)
                append(""","closed":""").append(stroke.closed)
                append("""},"geometry":{"type":"LineString","coordinates":[""")
                stroke.points.forEachIndexed { i, p ->
                    if (i > 0) append(',')
                    append('[').append(p.lon).append(',').append(p.lat).append(']')
                }
                append("]}}")
            }
            fun marker(p: LatLon, label: String) {
                append(""",{"type":"Feature","properties":{"end":"$label"},"geometry":{"type":"Point","coordinates":[${p.lon},${p.lat}]}}""")
            }
            marker(start, if (loop) "Start & finish" else "Start")
            if (!loop) marker(end, "Finish")
            if (section != null) for (point in section.points) {
                if (point.metres <= section.startMetres || point.metres >= section.endMetres) continue
                val p = section.vertices[point.vertex]
                append(""",{"type":"Feature","properties":{"control":""").append(JsonPrimitive(point.name))
                append("""},"geometry":{"type":"Point","coordinates":[${p.longitude},${p.latitude}]}}""")
            }
            append("]}")
        }
    }

    /**
     * The position dot and its 68% accuracy circle. r0 is the circle radius in style pixels at zoom 0
     * (512 px world), which the template's exponential zoom ramp scales; unknown accuracy draws no circle.
     * Whole metres, as they are written: at rest anything finer would draw the map again with every position.
     */
    fun positionGeoJson(fix: PositionFix?, fresh: Boolean): String {
        fix ?: return EMPTY
        val metresPerPixelZ0 = 40_075_016.686 * cos(Math.toRadians(fix.latitude)) / 512
        val r0 = round(fix.horizontalAccuracyMetres ?: 0.0) / metresPerPixelZ0
        return """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"r0":$r0,"fresh":$fresh},""" +
            """"geometry":{"type":"Point","coordinates":[${fix.longitude},${fix.latitude}]}}]}"""
    }

    fun pointGeoJson(p: LatLon): String =
        """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[${p.lon},${p.lat}]}}]}"""
}
