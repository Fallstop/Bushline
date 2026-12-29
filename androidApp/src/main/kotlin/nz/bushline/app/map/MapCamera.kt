package nz.bushline.app.map

import android.content.res.Resources
import android.graphics.PointF
import android.graphics.RectF
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.topo.TopoDetail
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.geojson.Point
import kotlin.math.ceil

/** Feature hit by a tap on the map, resolved to DOC asset IDs. */
sealed interface MapTap {
    data class Track(val assetId: String) : MapTap
    data class Waypoint(val index: Int) : MapTap
    /** A hut or a campsite: both are named DOC points. */
    data class Hut(val assetId: String) : MapTap
    data class Place(val id: String) : MapTap
    /** An offline area's ring, drawn only while Offline maps is open. */
    data class Area(val id: String) : MapTap
    data object You : MapTap
    data object Nothing : MapTap
}

/** A tap and where it landed; plan mode uses the location, explore mode the feature. */
data class Tapped(val what: MapTap, val at: LatLon)

/** Insets in physical pixels that the map should keep clear when centring and framing. */
data class MapInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

object MapCamera {
    /** The North, South and Stewart islands, framed when there is no saved camera. */
    val MAINLAND = BoundingBox(166.4, -47.3, 178.6, -34.4)

    /** Reopens where the user left off; with nothing saved the caller frames the country once laid out. */
    fun configure(m: MapLibreMap, initial: CameraReadout?, focus: MapFocus) {
        with(m.uiSettings) {
            // Bushline draws its own compass, scale and full source credits.
            isAttributionEnabled = false
            isLogoEnabled = false
            isCompassEnabled = false
            isTiltGesturesEnabled = false
        }
        m.setMinZoomPreference(3.0)
        m.setMaxZoomPreference(16.5)
        val c = initial ?: CameraReadout(MAINLAND.center, 4.6, 0.0, 0.0)
        focus.setCoverage(m, null, c.target)
        m.cameraPosition = CameraPosition.Builder().target(LatLng(c.target.lat, c.target.lon)).zoom(c.zoom).bearing(c.bearing).build()
    }

    /**
     * Where MapLibre puts the camera's target, in the view's pixels. It rounds the view up to whole logical
     * pixels, so half the view is up to a pixel off, and the map would creep by that with every move of the sheet.
     */
    fun middle(view: MapView, pad: MapInsets = MapInsets()): PointF {
        val ratio = view.pixelRatio
        fun whole(pixels: Int) = ceil(pixels / ratio) * ratio
        return PointF((pad.left + whole(view.width) - pad.right) / 2, (pad.top + whole(view.height) - pad.bottom) / 2)
    }

    /**
     * [pixelRatio] is the MapView's own ratio: MapLibre reports metres per logical pixel and scales
     * screen points by this ratio in Projection, so dividing gives metres per physical pixel.
     */
    fun readout(m: MapLibreMap, pixelRatio: Float, includeBounds: Boolean = true): CameraReadout {
        val p = m.cameraPosition
        val t = p.target?.wrap() ?: LatLng(0.0, 0.0)
        val mpp = m.projection.getMetersPerPixelAtLatitude(t.latitude) / pixelRatio
        // Instruments need bearing and scale every frame; visible-region projection is only used at rest.
        val bounds = if (includeBounds) {
            val b = m.projection.visibleRegion.latLngBounds
            runCatching { BoundingBox(b.longitudeWest, b.latitudeSouth, b.longitudeEast, b.latitudeNorth) }.getOrNull()
        } else null
        return CameraReadout(LatLon(t.latitude, t.longitude), p.zoom, p.bearing, mpp, bounds)
    }

    /** What the OSM map in [view] lacks, by the paper drawn for its missing tiles. */
    fun osmDetail(m: MapLibreMap, view: MapView): TopoDetail {
        val all = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        return when {
            m.queryRenderedFeatures(all, AlidadeStyle.MISSING_PAPER).isEmpty() -> TopoDetail.Normal
            m.queryRenderedFeatures(middle(view), AlidadeStyle.MISSING_PAPER).isEmpty() -> TopoDetail.Partial
            else -> TopoDetail.Missing
        }
    }

    fun hitTest(m: MapLibreMap, point: LatLng, planning: Boolean = false): MapTap {
        val s = m.projection.toScreenLocation(point)
        // Tracks are a few pixels wide; search a finger-sized box rather than a single point.
        val r = 22f * Resources.getSystem().displayMetrics.density
        val box = RectF(s.x - r, s.y - r, s.x + r, s.y + r)
        if (planning) {
            // A small radius lets two deliberate taps draw a short leg.
            val r = 8f * Resources.getSystem().displayMetrics.density
            m.queryRenderedFeatures(RectF(s.x - r, s.y - r, s.x + r, s.y + r), "${UserOverlays.PLAN}-points")
                .firstOrNull()?.getNumberProperty("n")?.let { return MapTap.Waypoint(it.toInt() - 1) }
        }
        if (m.queryRenderedFeatures(box, "position-dot").isNotEmpty()) return MapTap.You
        m.queryRenderedFeatures(box, *UserOverlays.TAPPABLE).firstOrNull()?.getStringProperty("id")?.let { return MapTap.Place(it) }
        if (!planning) m.queryRenderedFeatures(s, AreaOverlay.HIT).firstOrNull()?.getStringProperty("id")?.let { return MapTap.Area(it) }
        m.queryRenderedFeatures(box, *AlidadeStyle.POINT_LAYERS).firstOrNull { it.geometry() is Point && it.hasProperty("assetId") }
            ?.let { return MapTap.Hut(it.getStringProperty("assetId")) }
        if (planning) return MapTap.Nothing
        m.queryRenderedFeatures(box, *AlidadeStyle.TRACK_LAYERS).firstOrNull { it.hasProperty("assetId") }
            ?.let { return MapTap.Track(it.getStringProperty("assetId")) }
        return MapTap.Nothing
    }
}
