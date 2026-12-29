package nz.bushline.app.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.RoutePlanner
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
    private const val TRAIL = "bl-recent"
    private const val USER = "bl-user-"
    private val INK = hex(nz.bushline.app.theme.Alidade.Ink)
    private val ROUTE = hex(nz.bushline.app.theme.Alidade.RouteInk)
    private val ACCENT = hex(nz.bushline.app.theme.Alidade.Marker)
    private fun hex(c: androidx.compose.ui.graphics.Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)
    /** User rasters go over the basemap but under DOC data, so tracks and huts stay readable. */
    private const val RASTER_BELOW = "coverage-mask"
    private const val LINES_BELOW = "vec-water-label"
    val TAPPABLE = arrayOf("$PLACES-dot")
    /** As closed DOC tracks fade (alidade-design.md, Track cartography), so does a closed stretch of your route. */
    private const val CLOSED_OPACITY = 0.45f

    private fun width(a: Float, b: Float) = PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(),
        Expression.stop(11, a), Expression.stop(16, b)))

    fun install(s: Style) {
        if (s.getSource(SHOWN) != null) return
        listOf(SHOWN, PLAN, PLACES, PIN).forEach { s.addSource(GeoJsonSource(it)) }
        val below = LINES_BELOW.takeIf { s.getLayer(it) != null }
        fun line(id: String, src: String, vararg p: org.maplibre.android.style.layers.PropertyValue<*>) =
            LineLayer(id, src).withProperties(PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND), *p)
                .also { if (below != null) s.addLayerBelow(it, below) else s.addLayer(it) }
        val walk = Expression.eq(Expression.get("kind"), Expression.literal("walk"))
        line("$SHOWN-casing", SHOWN, PropertyFactory.lineColor("#ffffff"), width(6f, 11f))
        val doc = Expression.eq(Expression.get("kind"), Expression.literal("doc"))
        line("$SHOWN-line", SHOWN, PropertyFactory.lineColor(Expression.switchCase(walk, Expression.literal("#1f63c6"),
            doc, Expression.literal(hex(nz.bushline.app.theme.Alidade.Track)), Expression.literal(ROUTE))), width(3.5f, 5f))
        line("$PLAN-casing", PLAN, PropertyFactory.lineColor("#ffffff"), width(7f, 10f))
        line("$PLAN-follow", PLAN, PropertyFactory.lineColor(ROUTE), width(3.5f, 5f), PropertyFactory.lineOpacity(
            Expression.switchCase(Expression.has("closed"), Expression.literal(CLOSED_OPACITY), Expression.literal(1f)),
        )).setFilter(Expression.eq(Expression.get("mode"), "follow"))
        line("$PLAN-straight", PLAN, PropertyFactory.lineColor(ROUTE), width(2.5f, 4f), PropertyFactory.lineDasharray(arrayOf(1.6f, 1.4f)))
            .setFilter(Expression.eq(Expression.get("mode"), "straight"))
        s.addLayer(CircleLayer("$PLAN-selected", PLAN).withProperties(
            PropertyFactory.circleRadius(14f), PropertyFactory.circleColor("#ffffff"),
            PropertyFactory.circleStrokeColor(ACCENT), PropertyFactory.circleStrokeWidth(3f),
        ).withFilter(Expression.eq(Expression.get("n"), Expression.literal(0))))
        s.addLayer(CircleLayer("$PLAN-points", PLAN).withProperties(
            PropertyFactory.circleRadius(9f), PropertyFactory.circleColor(Expression.switchCase(
                Expression.eq(Expression.get("role"), "start"), Expression.literal(ROUTE), Expression.literal("#ffffff"))),
            PropertyFactory.circleStrokeColor(ROUTE), PropertyFactory.circleStrokeWidth(2f),
        ).withFilter(Expression.has("n")))
        s.addLayer(SymbolLayer("$PLAN-numbers", PLAN).withProperties(
            PropertyFactory.textField(Expression.toString(Expression.get("n"))), PropertyFactory.textSize(10.5f),
            PropertyFactory.textFont(arrayOf("Noto Sans Medium")), PropertyFactory.textAllowOverlap(true), PropertyFactory.textIgnorePlacement(true),
            PropertyFactory.textColor(Expression.switchCase(Expression.eq(Expression.get("role"), "start"), Expression.literal("#ffffff"), Expression.literal(ROUTE))),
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

    /** Create the second source only for a live trail. The historical one shares SHOWN with saved walks. */
    fun setRecent(s: Style, geoJson: String) {
        if (s.getSource(TRAIL) == null) {
            if (geoJson == AlidadeStyle.EMPTY) return
            s.addSource(GeoJsonSource(TRAIL))
            fun stroke(id: String, colour: String, small: Float, large: Float) {
                val line = LineLayer(id, TRAIL).withProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(colour), width(small, large),
                )
                s.addLayerBelow(line, "$PLAN-casing")
            }
            stroke("$TRAIL-casing", "#ffffff", 6f, 11f)
            stroke("$TRAIL-line", "#1f63c6", 3.5f, 5f)
        }
        set(s, TRAIL, geoJson)
    }

    fun set(s: Style, source: String, geoJson: String) { s.getSourceAs<GeoJsonSource>(source)?.setGeoJson(geoJson) }

    /** Owned by the visible route. Closing it releases large GPX strings and every leg immediately. */
    class RouteGeometry {
        private data class Drawn(val legs: List<Leg>, val waypoints: List<LatLon>, val arriving: Boolean, val json: String)
        private var last: Drawn? = null
        private var features = java.util.IdentityHashMap<Leg, String>()

        /**
         * A new tap only serializes new legs. No copying of Pt lists or per-vertex strings.
         * The first waypoint is the start, unless it is the only one and the plan is [arriving] there.
         */
        @Synchronized fun draw(legs: List<Leg>, waypoints: List<LatLon>, arriving: Boolean = false): String {
            last?.let { if (it.legs === legs && it.waypoints == waypoints && it.arriving == arriving) return it.json }
            val next = java.util.IdentityHashMap<Leg, String>(legs.size)
            val items = ArrayList<String>(legs.size + waypoints.size)
            for ((index, leg) in legs.withIndex()) {
                if (RoutePlanner.isGap(legs, index)) continue
                val shape = features[leg] ?: buildString(leg.points.size * 24 + 100) { appendLeg(leg) }
                next[leg] = shape
                if (shape.isNotEmpty()) items.add(shape)
            }
            features = next
            waypoints.forEachIndexed { i, p ->
                // On a loop the start is also the finish. Keep marker 1
                // legible and tappable, and both entries in the point list.
                if (i > 0 && i == waypoints.lastIndex && p == waypoints.first()) return@forEachIndexed
                items.add(feature("""{"n":${i + 1},"role":"${if (i == 0 && !arriving) "start" else "via"}"}""", point(p)))
            }
            return collection(items).also { last = Drawn(legs, waypoints, arriving, it) }
        }

    }

    /** Same strokes for the GPX preview and the saved line. Append directly to the caller's
     * buffer so a large import doesn't make an intermediate string for every leg. */
    fun StringBuilder.appendLeg(leg: Leg) {
        var first = true
        for (stroke in leg.strokes()) {
            if (stroke.points.size < 2) continue
            if (!first) append(',')
            first = false
            append("""{"type":"Feature","properties":{"mode":"""")
            append(if (stroke.straight) "straight" else "follow").append('"')
            if (stroke.closed) append(""","closed":true""")
            append("""},"geometry":{"type":"LineString","coordinates":[""")
            stroke.points.forEachIndexed { i, p ->
                if (i > 0) append(',')
                append('[').append(p.lon).append(',').append(p.lat).append(']')
            }
            append("]}}")
        }
    }

    fun selectPoint(style: Style, index: Int?) {
        val number = index?.plus(1) ?: 0
        style.getLayerAs<CircleLayer>("$PLAN-selected")?.setFilter(Expression.eq(Expression.get("n"), Expression.literal(number)))
    }

    /** A saved route ([walk] false) or a recording's runs, each run its own line. */
    fun shownGeoJson(lines: List<List<LatLon>>, walk: Boolean): String = lines(lines, if (walk) "walk" else "route")

    /** A DOC walk's line, drawn in the selected DOC track's colour. */
    fun docGeoJson(lines: List<List<LatLon>>): String = lines(lines, "doc")

    private fun lines(lines: List<List<LatLon>>, kind: String): String = buildString(48 + lines.sumOf { it.size } * 24) {
        append("""{"type":"FeatureCollection","features":[""")
        var first = true
        for (part in lines) {
            if (part.size < 2) continue
            if (!first) append(',')
            first = false
            append("""{"type":"Feature","properties":{"kind":"$kind"},"geometry":{"type":"LineString","coordinates":[""")
            part.forEachIndexed { i, p ->
                if (i > 0) append(',')
                append('[').append(p.lon).append(',').append(p.lat).append(']')
            }
            append("]}}")
        }
        append("]}")
    }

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
                        ImageSource(id, quad(l.corners.map { it.latLon }), bmp)
                    }
                } ?: return@forEachIndexed
                s.addSource(source)
                s.addLayerBelow(RasterLayer(id, id), below)
            } else if (l.kind == UserLayer.Kind.IMAGE && l.corners.size == 4) {
                // A saved edit and a cancelled preview both end here.
                image(s, l.id)?.setCoordinates(quad(l.corners.map { it.latLon }))
            }
            s.getLayerAs<RasterLayer>(id)?.setProperties(PropertyFactory.rasterOpacity(l.opacity),
                PropertyFactory.visibility(if (l.visible) Property.VISIBLE else Property.NONE))
        }
    }

    internal fun image(style: Style, id: String) = style.getSourceAs<ImageSource>(USER + id)

    internal fun quad(points: List<LatLon>): LatLngQuad {
        fun at(i: Int) = LatLng(points[i].lat, points[i].lon)
        return LatLngQuad(at(0), at(1), at(2), at(3))
    }

    private fun decode(l: UserLayer, files: File): Bitmap? {
        val f = l.file?.let { File(files, it) }?.takeIf { it.isFile && it.parentFile == files } ?: return null
        if (f.extension == nz.bushline.app.library.ImagePin.EXTENSION) return nz.bushline.app.library.ImagePin.read(f)
        // An older layer's saved corners refer to the unrotated pixel data.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(f.path, it) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun feature(props: String, geometry: String) = """{"type":"Feature","properties":$props,"geometry":$geometry}"""
    private fun collection(f: List<String>) = """{"type":"FeatureCollection","features":[${f.joinToString(",")}]}"""
    private fun point(p: LatLon) = """{"type":"Point","coordinates":[${p.lon},${p.lat}]}"""
    private fun jsonString(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
}
