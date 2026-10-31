package nz.bushline.spike.terrain.scene

import earth.worldwind.WorldWind
import earth.worldwind.geom.AltitudeMode
import earth.worldwind.geom.Angle.Companion.degrees
import earth.worldwind.geom.LookAt
import earth.worldwind.geom.Position
import earth.worldwind.geom.Sector
import earth.worldwind.globe.terrain.BasicTessellator
import earth.worldwind.layer.RenderableLayer
import earth.worldwind.render.image.ImageSource
import earth.worldwind.shape.SurfaceImage
import nz.bushline.spike.terrain.elevation.HeightGrid
import nz.bushline.spike.terrain.elevation.LocalGridElevationCoverage
import nz.bushline.spike.terrain.elevation.geoidFor
import nz.bushline.spike.terrain.overlay.GeoPoi
import nz.bushline.spike.terrain.overlay.GeoRoute
import nz.bushline.spike.terrain.overlay.WorldWindOverlays

/** Explicit, exhaustive engine configuration: nothing the spike did not add is left in the globe or layers. */
object TerrainScene {
    /** Entries are cached tile-child arrays (WorldWind counts each as size 1); default is 300. */
    const val TESSELLATOR_TILE_CACHE_ENTRIES = 120L

    fun install(
        engine: WorldWind,
        grid: HeightGrid,
        drape: ImageSource,
        routes: List<GeoRoute>,
        pois: List<GeoPoi>,
    ): LocalGridElevationCoverage {
        val globe = engine.globe
        globe.geoid = geoidFor(grid.provenance)
        globe.verticalExaggeration = 1.0
        val coverage = LocalGridElevationCoverage(grid)
        globe.elevationModel.clearCoverages()
        globe.elevationModel.addCoverage(coverage)
        (engine.tessellator as? BasicTessellator)?.setupTileCache(TESSELLATOR_TILE_CACHE_ENTRIES)

        engine.layers.clearLayers()
        engine.layers.addLayer(RenderableLayer("Local drape (synthetic)").apply {
            addRenderable(SurfaceImage(sectorOf(grid), drape))
        })
        engine.layers.addLayer(RenderableLayer("Canonical routes and POIs").apply {
            routes.forEach { addRenderable(WorldWindOverlays.routePath(it)) }
            pois.forEach { addRenderable(WorldWindOverlays.poiPlacemark(it)) }
        })
        return coverage
    }

    fun sectorOf(grid: HeightGrid): Sector =
        Sector.fromDegrees(grid.minLatitude, grid.minLongitude, grid.deltaLatitude, grid.deltaLongitude)

    /** Oblique view across the ridge so silhouettes and parallax are visible at exaggeration 1. */
    fun defaultLookAt(grid: HeightGrid) = LookAt(
        position = Position.fromDegrees(
            grid.minLatitude + grid.deltaLatitude / 2, grid.minLongitude + grid.deltaLongitude / 2, 900.0
        ),
        altitudeMode = AltitudeMode.ABSOLUTE,
        range = 11_000.0,
        heading = 300.0.degrees,
        tilt = 68.0.degrees,
        roll = 0.0.degrees,
    )
}
