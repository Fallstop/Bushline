package nz.bushline.spike.terrain.pick

import earth.worldwind.geom.Position
import nz.bushline.spike.terrain.elevation.HeightGrid
import nz.bushline.spike.terrain.overlay.GeoPoint
import kotlin.math.abs

sealed interface TerrainPick {
    /** The ray missed every rendered terrain tile. */
    data object Sky : TerrainPick

    /** Hit the globe outside the loaded elevation grid. */
    data class OutsideCoverage(val point: GeoPoint) : TerrainPick

    /** Hit mesh drawn over a nodata cell (WorldWind 2.0.6 renders those at height 0; see docs). */
    data class MissingTerrain(val point: GeoPoint) : TerrainPick

    /** Hit mesh whose height disagrees with the DEM beyond budget, e.g. a skirt or a slope into a hole. */
    data class InconsistentSurface(val point: GeoPoint, val demHeight: Float, val meshHeight: Double) : TerrainPick

    /** Valid ground. [demHeight] is the canonical value to persist; [meshHeight] is what was drawn (VE removed). */
    data class Ground(val point: GeoPoint, val demHeight: Float, val meshHeight: Double) : TerrainPick
}

/**
 * Turns a raw WorldWind terrain intersection into an answer that is safe to persist. WorldWind's
 * `cartesianToGeographic` already divides altitude by vertical exaggeration, so [Position.altitude] is true-scale.
 */
class TerrainPickResolver(
    private val grid: HeightGrid,
    /** Allowed |mesh - DEM| in metres; mesh LOD is coarser than the grid, so this is a display budget. */
    private val maxMeshDemDiscrepancyM: Double = 50.0,
) {
    fun resolve(hit: Position?): TerrainPick {
        if (hit == null) return TerrainPick.Sky
        val point = GeoPoint(hit.latitude.inDegrees, hit.longitude.normalize180().inDegrees)
        if (!grid.contains(point.latitude, point.longitude)) return TerrainPick.OutsideCoverage(point)
        val dem = grid.sample(point.latitude, point.longitude) ?: return TerrainPick.MissingTerrain(point)
        return if (abs(hit.altitude - dem) > maxMeshDemDiscrepancyM) {
            TerrainPick.InconsistentSurface(point, dem, hit.altitude)
        } else {
            TerrainPick.Ground(point, dem, hit.altitude)
        }
    }
}
