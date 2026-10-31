package nz.bushline.spike.terrain.elevation

import earth.worldwind.geom.Angle
import earth.worldwind.geom.Sector
import earth.worldwind.globe.elevation.coverage.AbstractElevationCoverage
import earth.worldwind.globe.elevation.coverage.ElevationCoverage.Companion.MISSING_DATA
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Serves an in-memory [HeightGrid] through WorldWind 2.0.6's public coverage interface. No network, cache or
 * retrieval path is involved. Missing cells are left untouched in grid requests, as WorldWind expects of a
 * coverage that does not cover a location.
 */
class LocalGridElevationCoverage(val grid: HeightGrid) : AbstractElevationCoverage() {
    init {
        displayName = grid.provenance.sourceId
    }

    override fun clear() = Unit

    override fun doGetElevation(latitude: Angle, longitude: Angle, retrieve: Boolean) =
        grid.sample(latitude.inDegrees, longitude.inDegrees) ?: MISSING_DATA

    override fun doGetElevationGrid(gridSector: Sector, gridWidth: Int, gridHeight: Int, result: FloatArray) {
        val minLat = gridSector.minLatitude.inDegrees
        val maxLat = gridSector.maxLatitude.inDegrees
        val minLon = gridSector.minLongitude.inDegrees
        val maxLon = gridSector.maxLongitude.inDegrees
        if (maxLat < grid.minLatitude || minLat > grid.maxLatitude) return
        if (maxLon < grid.minLongitude || minLon > grid.maxLongitude) return
        val dLat = if (gridHeight > 1) (maxLat - minLat) / (gridHeight - 1) else 0.0
        val dLon = if (gridWidth > 1) (maxLon - minLon) / (gridWidth - 1) else 0.0
        var index = 0
        for (r in 0 until gridHeight) {
            val lat = if (r == gridHeight - 1) maxLat else minLat + r * dLat
            for (c in 0 until gridWidth) {
                val lon = if (c == gridWidth - 1) maxLon else minLon + c * dLon
                grid.sample(lat, lon)?.let { result[index] = it }
                index++
            }
        }
    }

    override fun doGetElevationLimits(sector: Sector, result: FloatArray) {
        val rowSpacing = grid.latitudeSpacing
        val columnSpacing = grid.longitudeSpacing
        val r0 = floor((sector.minLatitude.inDegrees - grid.minLatitude) / rowSpacing).toInt().coerceAtLeast(0)
        val r1 = ceil((sector.maxLatitude.inDegrees - grid.minLatitude) / rowSpacing).toInt().coerceAtMost(grid.rows - 1)
        val c0 = floor((sector.minLongitude.inDegrees - grid.minLongitude) / columnSpacing).toInt().coerceAtLeast(0)
        val c1 = ceil((sector.maxLongitude.inDegrees - grid.minLongitude) / columnSpacing).toInt().coerceAtMost(grid.columns - 1)
        if (r0 > r1 || c0 > c1) return
        for (r in r0..r1) for (c in c0..c1) {
            val h = grid.post(r, c)
            if (h.isNaN()) continue
            if (result[0] > h) result[0] = h
            if (result[1] < h) result[1] = h
        }
    }
}
