package nz.bushline.app.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.strokes
import nz.bushline.shared.plan.UserLayer
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import androidx.compose.ui.graphics.toArgb
import java.io.File

/**
 * What the user draws or brings, added to the live style at runtime. Lines are pencil-dark like a
 * route ruled onto a paper map; straight legs are dashed so they never pass for a path.
 */
object UserOverlays {
    const val PLAN = "bl-plan"
    const val SHOWN = "bl-shown"
    const val PLACES = "bl-places"
    const val PIN = "bl-pin"
    private const val USER = "bl-user-"
    private val INK = hex(nz.bushline.app.theme.Alidade.Ink)
    private val ACCENT = hex(nz.bushline.app.theme.Alidade.Marker)
    private fun hex(c: androidx.compose.ui.graphics.Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)
    /** User rasters go over the basemap but under DOC data, so tracks and huts stay readable. */
    private const val RASTER_BELOW = "coverage-mask"
    private const val LINES_BELOW = "vec-water-label"
    val TAPPABLE = arrayOf("$PLACES-dot")
    /** As closed DOC tracks fade (alidade-design.md, Track cartography), so does a closed stretch of your route. */
    private const val CLOSED_OPACITY = 0.45f

    fun install(s: Style) {
        if (s.getSource(SHOWN) != null) return
        listOf(SHOWN, PLAN, PLACES, PIN).forEach { s.addSource(GeoJsonSource(it)) }
        val below = LINES_BELOW.takeIf { s.getLayer(it) != null }
        fun line(id: String, src: String, vararg p: org.maplibre.android.style.layers.PropertyValue<*>) =
            LineLayer(id, src).withProperties(PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), *p)
                .also { if (below != null) s.addLayerBelow(it, below) else s.addLayer(it) }
        val width = { a: Float, b: Float -> PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(),
            Expression.stop(11, a), Expression.stop(16, b))) }
        val walk = Expression.eq(Expression.get("kind"), Expression.literal("walk"))
        line("$SHOWN-casing", SHOWN, PropertyFactory.lineColor("#ffffff"), width(6f, 11f))
        val doc = Expression.eq(Expression.get("kind"), Expression.literal("doc"))
        line("$SHOWN-line", SHOWN, PropertyFactory.lineColor(Expression.switchCase(walk, Expression.literal("#1f63c6"),
            doc, Expression.literal(hex(nz.bushline.app.theme.Alidade.Track)), Expression.literal(INK))), width(3f, 5f))
        line("$PLAN-casing", PLAN, PropertyFactory.lineColor("#ffffff"), width(6f, 10f))
        line("$PLAN-follow", PLAN, PropertyFactory.lineColor(INK), width(3f, 5f), PropertyFactory.lineOpacity(
            Expression.switchCase(Expression.has("closed"), Expression.literal(CLOSED_OPACITY), Expression.literal(1f)),
        )).setFilter(Expression.eq(Expression.get("mode"), "follow"))
        line("$PLAN-straight", PLAN, PropertyFactory.lineColor(INK), width(2.5f, 4f), PropertyFactory.lineDasharray(arrayOf(1.6f, 1.4f)))
            .setFilter(Expression.eq(Expression.get("mode"), "straight"))
        s.addLayer(CircleLayer("$PLAN-points", PLAN).withProperties(
            PropertyFactory.circleRadius(9f), PropertyFactory.circleColor(Expression.switchCase(
                Expression.eq(Expression.get("role"), "start"), Expression.literal(INK), Expression.literal("#ffffff"))),
            PropertyFactory.circleStrokeColor(INK), PropertyFactory.circleStrokeWidth(2f),
        ).withFilter(Expression.has("n")))
        s.addLayer(SymbolLayer("$PLAN-numbers", PLAN).withProperties(
            PropertyFactory.textField(Expression.toString(Expression.get("n"))), PropertyFactory.textSize(10.5f),
            PropertyFactory.textFont(arrayOf("Noto Sans Medium")), PropertyFactory.textAllowOverlap(true), PropertyFactory.textIgnorePlacement(true),
            PropertyFactory.textColor(Expression.switchCase(Expression.eq(Expression.get("role"), "start"), Expression.literal("#ffffff"), Expression.literal(INK))),
        ).withFilter(Expression.has("n")))
        s.addLayer(CircleLayer("$PLACES-dot", PLACES).withProperties(
            PropertyFactory.circleRadius(6f), PropertyFactory.circleColor(ACCENT),
            PropertyFactory.circleStrokeColor("#ffffff"), PropertyFactory.circleStrokeWidth(2f)))
        s.addLayer(CircleLayer("$PIN-halo", PIN).withProperties(
            PropertyFactory.circleRadius(12f), PropertyFactory.circleColor("#ffffff"), PropertyFactory.circleOpacity(0.9f)))
        s.addLayer(CircleLayer(PIN, PIN).withProperties(
            PropertyFactory.circleRadius(7f), PropertyFactory.circleColor(ACCENT),
            PropertyFactory.circleStrokeColor(INK), PropertyFactory.circleStrokeWidth(1.5f)))
    }

    fun set(s: Style, source: String, geoJson: String) { s.getSourceAs<GeoJsonSource>(source)?.setGeoJson(geoJson) }

    private var lastPlan: Triple<List<Leg>, List<LatLon>, String>? = null

    /** The last result is reused while the legs are the same list: an imported route can have 100,000 points. */
    fun planGeoJson(legs: List<Leg>, waypoints: List<LatLon>): String {
        lastPlan?.let { (l, w, json) -> if (l === legs && w == waypoints) return json }
        return buildPlan(legs, waypoints).also { lastPlan = Triple(legs, waypoints, it) }
    }

    // By identity: editing an imported route keeps its legs, so only new legs are written out again.
    private val legFeatures = java.util.IdentityHashMap<Leg, String>()

    /** A leg's strokes: off the network dashed like a straight leg, a closed stretch faded like a closed DOC track. */
    private fun legFeature(l: Leg): String = legFeatures[l] ?: l.strokes().joinToString(",") { s ->
        feature("""{"mode":"${if (s.straight) "straight" else "follow"}"${if (s.closed) ""","closed":true""" else ""}}""", line(s.points.map { it.latLon }))
    }.also { if (legFeatures.size >= 512) legFeatures.clear(); legFeatures[l] = it }

    private fun buildPlan(legs: List<Leg>, waypoints: List<LatLon>): String {
        val f = mutableListOf<String>()
        legs.forEach { l -> f += legFeature(l) }
        waypoints.forEachIndexed { i, p -> f += feature("""{"n":${i + 1},"role":"${if (i == 0) "start" else "via"}"}""", point(p)) }
        return collection(f)
    }

    /** A saved route ([walk] false) or a recording's runs, each run its own line. */
    fun shownGeoJson(lines: List<List<LatLon>>, walk: Boolean): String = lines(lines, if (walk) "walk" else "route")

    /** A DOC walk's line, drawn in the selected DOC track's colour. */
    fun docGeoJson(lines: List<List<LatLon>>): String = lines(lines, "doc")

    private fun lines(lines: List<List<LatLon>>, kind: String): String =
        collection(lines.filter { it.size >= 2 }.map { feature("""{"kind":"$kind"}""", line(it)) })

    fun placesGeoJson(places: List<Pair<String, LatLon>>): String =
        collection(places.map { (id, p) -> feature("""{"id":${jsonString(id)}}""", point(p)) })

    fun pointGeoJson(p: LatLon?): String = collection(listOfNotNull(p?.let { feature("{}", point(it)) }))

    /** Pinned images [syncLayers] still has to add, decoded from [files]. Reads and decodes from disk: call off the main thread. */
    fun decodeImages(layers: List<UserLayer>, files: File): Map<String, Bitmap> =
        layers.filter { it.kind == UserLayer.Kind.IMAGE }.mapNotNull { l -> decode(l, files)?.let { l.id to it } }.toMap()

    /**
     * MapLibre 13.7.1 only counts an image source as loaded once it has drawn it, so a hidden pinned
     * image left the map loading for ever: it never reported a complete frame or went idle. A hidden
     * image is therefore kept out of the style altogether.
     */
    private fun inStyle(l: UserLayer) = l.kind != UserLayer.Kind.IMAGE || l.visible

    /** Shown image layers whose source is not in [s] yet. */
    fun missingImages(s: Style, layers: List<UserLayer>) =
        layers.filter { it.kind == UserLayer.Kind.IMAGE && inStyle(it) && s.getSource(USER + it.id) == null }

    /** Brings the style's user rasters in line with [layers]: added, restyled or removed. */
    fun syncLayers(s: Style, layers: List<UserLayer>, images: Map<String, Bitmap>) {
        val shown = layers.filter(::inStyle)
        val wanted = shown.map { USER + it.id }.toSet()
        s.layers.map { it.id }.filter { it.startsWith(USER) && it !in wanted }.forEach { s.removeLayer(it) }
        s.sources.map { it.id }.filter { it.startsWith(USER) && it !in wanted }.forEach { s.removeSource(it) }
        val top = RASTER_BELOW.takeIf { s.getLayer(it) != null } ?: AlidadeStyle.TRACK_HALO
        shown.forEachIndexed { i, l ->
            val id = USER + l.id
            if (s.getSource(id) == null) {
                // Later layers draw above earlier ones; an image shown again goes back to its own place.
                val below = shown.drop(i + 1).map { USER + it.id }.firstOrNull { s.getLayer(it) != null } ?: top
                val source = when (l.kind) {
                    UserLayer.Kind.TILES -> l.url?.takeIf(UserLayer::validTileUrl)?.let { RasterSource(id, TileSet("2.2.0", it), 256) }
                    UserLayer.Kind.IMAGE -> images[l.id]?.takeIf { l.corners.size == 4 }?.let { bmp ->
                        val c = l.corners.map { LatLng(it.lat, it.lon) }
                        ImageSource(id, LatLngQuad(c[0], c[1], c[2], c[3]), bmp)
                    }
                } ?: return@forEachIndexed
                s.addSource(source)
                s.addLayerBelow(RasterLayer(id, id), below)
            }
            s.getLayerAs<RasterLayer>(id)?.setProperties(PropertyFactory.rasterOpacity(l.opacity),
                PropertyFactory.visibility(if (l.visible) Property.VISIBLE else Property.NONE))
        }
    }

    private fun decode(l: UserLayer, files: File): Bitmap? {
        val f = l.file?.let { File(files, it) }?.takeIf { it.isFile && it.parentFile == files } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(f.path, it) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun feature(props: String, geometry: String) = """{"type":"Feature","properties":$props,"geometry":$geometry}"""
    private fun collection(f: List<String>) = """{"type":"FeatureCollection","features":[${f.joinToString(",")}]}"""
    private fun point(p: LatLon) = """{"type":"Point","coordinates":[${p.lon},${p.lat}]}"""
    private fun line(ps: List<LatLon>) = """{"type":"LineString","coordinates":${ps.joinToString(",", "[", "]") { "[${it.lon},${it.lat}]" }}}"""
    private fun jsonString(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
}
