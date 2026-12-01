package nz.bushline.app.map

import android.content.res.Resources
import android.graphics.RectF
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Point

/** Feature hit by a tap on the map, resolved to DOC asset IDs. */
sealed interface MapTap {
    data class Track(val assetId: String) : MapTap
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
    /** New Zealand's mainland and outlying islands: the limit for the camera target. */
    private val NZ = LatLngBounds.from(-34.0, 179.0, -47.5, 166.0)
    /** The North, South and Stewart islands, framed when there is no saved camera. */
    val MAINLAND = BoundingBox(166.4, -47.3, 178.6, -34.4)

    /**
     * The whole country is always reachable: your position or a pasted coordinate may lie outside every
     * installed map, and an empty map there is more honest than a camera that refuses to go. A verified
     * release that serves more than that widens the limit to everything it covers.
     */
    fun limit(m: MapLibreMap, release: VerifiedRelease?) {
        val served = release?.indices?.map { it.layer.bounds }.orEmpty()
        m.setLatLngBoundsForCameraTarget(LatLngBounds.from(
            maxOf(NZ.latitudeNorth, served.maxOfOrNull { it.north } ?: NZ.latitudeNorth),
            maxOf(NZ.longitudeEast, served.maxOfOrNull { it.east } ?: NZ.longitudeEast),
            minOf(NZ.latitudeSouth, served.minOfOrNull { it.south } ?: NZ.latitudeSouth),
            minOf(NZ.longitudeWest, served.minOfOrNull { it.west } ?: NZ.longitudeWest),
        ))
        m.setMinZoomPreference(4.0)
    }

    /** Reopens where the user left off; with nothing saved the caller frames the country once laid out. */
    fun configure(m: MapLibreMap, initial: CameraReadout?) {
        with(m.uiSettings) {
            // Bushline draws its own compass, scale and full source credits.
            isAttributionEnabled = false
            isLogoEnabled = false
            isCompassEnabled = false
            isTiltGesturesEnabled = false
        }
        limit(m, null)
        m.setMaxZoomPreference(16.5)
        val c = initial ?: CameraReadout(MAINLAND.center, 4.6, 0.0, 0.0)
        m.cameraPosition = CameraPosition.Builder().target(LatLng(c.target.lat, c.target.lon)).zoom(c.zoom).bearing(c.bearing).build()
    }

    /**
     * [pixelRatio] is the MapView's own ratio: MapLibre reports metres per logical pixel and scales
     * screen points by this ratio in Projection, so dividing gives metres per physical pixel.
     */
    fun readout(m: MapLibreMap, pixelRatio: Float, includeBounds: Boolean = true): CameraReadout {
        val p = m.cameraPosition
        val t = p.target ?: LatLng(0.0, 0.0)
        val mpp = m.projection.getMetersPerPixelAtLatitude(t.latitude) / pixelRatio
        // Instruments need bearing and scale every frame; visible-region projection is only used at rest.
        val bounds = if (includeBounds) {
            val b = m.projection.visibleRegion.latLngBounds
            runCatching { BoundingBox(b.longitudeWest, b.latitudeSouth, b.longitudeEast, b.latitudeNorth) }.getOrNull()
        } else null
        return CameraReadout(LatLon(t.latitude, t.longitude), p.zoom, p.bearing, mpp, bounds)
    }

    fun hitTest(m: MapLibreMap, point: LatLng): MapTap {
        val s = m.projection.toScreenLocation(point)
        // Tracks are a few pixels wide; search a finger-sized box rather than a single point.
        val r = 22f * Resources.getSystem().displayMetrics.density
        val box = RectF(s.x - r, s.y - r, s.x + r, s.y + r)
        if (m.queryRenderedFeatures(box, "position-dot").isNotEmpty()) return MapTap.You
        m.queryRenderedFeatures(box, *UserOverlays.TAPPABLE).firstOrNull()?.getStringProperty("id")?.let { return MapTap.Place(it) }
        m.queryRenderedFeatures(s, AreaOverlay.HIT).firstOrNull()?.getStringProperty("id")?.let { return MapTap.Area(it) }
        m.queryRenderedFeatures(box, *AlidadeStyle.POINT_LAYERS).firstOrNull { it.geometry() is Point && it.hasProperty("assetId") }
            ?.let { return MapTap.Hut(it.getStringProperty("assetId")) }
        m.queryRenderedFeatures(box, *AlidadeStyle.TRACK_LAYERS).firstOrNull { it.hasProperty("assetId") }
            ?.let { return MapTap.Track(it.getStringProperty("assetId")) }
        return MapTap.Nothing
    }
}
