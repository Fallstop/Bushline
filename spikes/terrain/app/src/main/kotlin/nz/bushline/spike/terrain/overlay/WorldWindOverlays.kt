package nz.bushline.spike.terrain.overlay

import earth.worldwind.geom.AltitudeMode
import earth.worldwind.geom.Position
import earth.worldwind.render.Color
import earth.worldwind.shape.Path
import earth.worldwind.shape.Placemark
import earth.worldwind.shape.ShapeAttributes

/**
 * One-way adapters from canonical features to WorldWind shapes. Shapes carry the feature id as `pickDelegate`, so
 * picks return ids, never renderer objects. Heights are not stored on features; shapes clamp to the drawn terrain.
 */
object WorldWindOverlays {
    fun routePath(route: GeoRoute): Path {
        val positions = route.points.map { Position.fromDegrees(it.latitude, it.longitude, 0.0) }
        val attributes = ShapeAttributes().apply {
            outlineColor = Color(1f, 0.82f, 0.1f, 1f)
            outlineWidth = 4f
        }
        return Path(positions, attributes).apply {
            altitudeMode = AltitudeMode.CLAMP_TO_GROUND
            // Surface shape: rasterised onto the terrain, so it cannot cut through a ridge between vertices.
            isFollowTerrain = true
            displayName = route.name
            pickDelegate = route.id
        }
    }

    fun poiPlacemark(poi: GeoPoi): Placemark {
        val position = Position.fromDegrees(poi.point.latitude, poi.point.longitude, 0.0)
        return Placemark.createWithColorAndSize(position, Color(0.95f, 0.95f, 0.95f, 1f), 14).apply {
            altitudeMode = AltitudeMode.CLAMP_TO_GROUND
            label = poi.name
            displayName = poi.name
            pickDelegate = poi.id
        }
    }
}
