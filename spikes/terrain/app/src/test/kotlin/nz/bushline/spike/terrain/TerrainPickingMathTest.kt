package nz.bushline.spike.terrain

import earth.worldwind.geom.Angle.Companion.fromDegrees
import earth.worldwind.geom.Camera
import earth.worldwind.geom.Line
import earth.worldwind.geom.Location
import earth.worldwind.geom.Position
import earth.worldwind.geom.Vec3
import earth.worldwind.globe.Globe
import earth.worldwind.globe.terrain.BasicTerrain
import earth.worldwind.globe.terrain.BasicTessellator
import earth.worldwind.globe.terrain.TerrainTile
import earth.worldwind.render.RenderContext
import earth.worldwind.util.LevelSet
import nz.bushline.spike.terrain.elevation.LocalGridElevationCoverage
import nz.bushline.spike.terrain.elevation.geoidFor
import nz.bushline.spike.terrain.pick.TerrainPick
import nz.bushline.spike.terrain.pick.TerrainPickResolver
import nz.bushline.spike.terrain.scene.TerrainScene
import nz.bushline.spike.terrain.fixture.SyntheticRidgeFixture as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Exercises WorldWind 2.0.6's own TerrainTile mesh build and BasicTerrain ray intersection on the CPU, using the
 * same path as `WorldWind.pickTerrainPosition`, with one 101x101-vertex tile over the 201x201-post fixture.
 */
class TerrainPickingMathTest {
    private val grid = F.build()
    private val resolver = TerrainPickResolver(grid)

    private class StripAccess : BasicTessellator() {
        fun strip(numLat: Int, numLon: Int) = assembleTriStripElements(numLat, numLon)
    }

    private fun terrainFor(globe: Globe): BasicTerrain {
        val sector = TerrainScene.sectorOf(grid)
        val levelSet = LevelSet(sector, sector, Location(sector.deltaLatitude, sector.deltaLongitude), 1, VERTS, VERTS)
        val tile = TerrainTile(sector, levelSet.firstLevel, 0, 0)
        val rc = RenderContext().apply {
            this.globe = globe
            camera = Camera()
            elevationModelTimestamp = globe.elevationModel.timestamp
            globeState = globe.state
        }
        tile.prepare(rc)
        return BasicTerrain(listOf(tile), sector, StripAccess().strip(VERTS + 2, VERTS + 2))
    }

    private fun globe(ve: Double = 1.0) = Globe(geoid = geoidFor(grid.provenance)).apply {
        verticalExaggeration = ve
        elevationModel.addCoverage(LocalGridElevationCoverage(grid))
    }

    private fun verticalRay(globe: Globe, lat: Double, lon: Double, fromAltitude: Double = 5000.0): Line {
        val origin = globe.geographicToCartesian(fromDegrees(lat), fromDegrees(lon), fromAltitude, Vec3())
        val normal = globe.geographicToCartesianNormal(fromDegrees(lat), fromDegrees(lon), Vec3())
        return Line(origin, normal.negate())
    }

    private fun pick(globe: Globe, terrain: BasicTerrain, ray: Line): Pair<TerrainPick, Vec3?> {
        val hit = Vec3()
        if (!terrain.intersect(ray, hit)) return resolver.resolve(null) to null
        return resolver.resolve(globe.cartesianToGeographic(hit.x, hit.y, hit.z, Position())) to hit
    }

    @Test
    fun verticalPickOnMeshVertexReturnsDemHeightAndLocation() {
        val globe = globe()
        val (pick, _) = pick(globe, terrainFor(globe), verticalRay(globe, F.CENTER_LAT, F.CENTER_LON))
        pick as TerrainPick.Ground
        assertEquals(F.CENTER_LAT, pick.point.latitude, 1e-7)
        assertEquals(F.CENTER_LON, pick.point.longitude, 1e-7)
        assertEquals(1900f, pick.demHeight, 0f)
        assertEquals(1900.0, pick.meshHeight, 0.05)
    }

    @Test
    fun midCellPickIsWithinDisplayBudget() {
        val globe = globe()
        val terrain = terrainFor(globe)
        for ((lat, lon) in listOf(-45.0123 to -150.0311, -44.9711 to -149.9877, -45.031 to -149.962)) {
            val (pick, _) = pick(globe, terrain, verticalRay(globe, lat, lon))
            pick as TerrainPick.Ground
            assertEquals(lat, pick.point.latitude, 1e-7)
            assertEquals(lon, pick.point.longitude, 1e-7)
            assertTrue("mesh ${pick.meshHeight} vs dem ${pick.demHeight}", abs(pick.meshHeight - pick.demHeight) < 15.0)
        }
    }

    @Test
    fun holesAndSurveyEdgesAreRejected() {
        val globe = globe()
        val terrain = terrainFor(globe)
        for (probe in listOf(F.HOLE_PROBE, F.EDGE_PROBE)) {
            val (pick, hit) = pick(globe, terrain, verticalRay(globe, probe.latitude, probe.longitude))
            assertTrue("$pick", pick is TerrainPick.MissingTerrain)
            // Documents WorldWind 2.0.6 behaviour: a hole is drawn as mesh at height 0, not omitted.
            val altitude = globe.cartesianToGeographic(hit!!.x, hit.y, hit.z, Position()).altitude
            assertEquals(0.0, altitude, 0.05)
        }
    }

    @Test
    fun skyAndOutsideCoverageReturnNoGround() {
        val globe = globe()
        val terrain = terrainFor(globe)
        val up = verticalRay(globe, F.CENTER_LAT, F.CENTER_LON).let { Line(it.origin, Vec3(it.direction).negate()) }
        assertEquals(TerrainPick.Sky, pick(globe, terrain, up).first)
        assertEquals(TerrainPick.Sky, pick(globe, terrain, verticalRay(globe, -46.0, -150.0)).first)
        val outside = resolver.resolve(Position.fromDegrees(-46.0, -150.0, 0.0))
        assertTrue(outside is TerrainPick.OutsideCoverage)
    }

    @Test
    fun ridgeOccludesTargetBehindIt() {
        val globe = globe()
        val terrain = terrainFor(globe)
        val camera = ridgeFrame(across = -3000.0, along = 2000.0)
        val target = ridgeFrame(across = 3000.0, along = 2000.0)
        val targetHeight = grid.sample(target.first, target.second)!!.toDouble()
        val eye = globe.geographicToCartesian(fromDegrees(camera.first), fromDegrees(camera.second), 600.0, Vec3())
        val goal = globe.geographicToCartesian(fromDegrees(target.first), fromDegrees(target.second), targetHeight, Vec3())
        val ray = Line(eye, Vec3(goal).subtract(eye).normalize())
        val (pick, hit) = pick(globe, terrain, ray)
        pick as TerrainPick.Ground
        assertTrue("hit should be well before target", eye.distanceTo(hit!!) < eye.distanceTo(goal) - 1000.0)
        assertTrue("hit should be on the ridge, got ${pick.demHeight}", pick.demHeight > 450f)
    }

    @Test
    fun exaggeratedMeshPicksTrueScaleHeight() {
        val globe = globe(ve = 2.5)
        val (pick, hit) = pick(globe, terrainFor(globe), verticalRay(globe, F.CENTER_LAT, F.CENTER_LON, 10_000.0))
        pick as TerrainPick.Ground
        assertEquals(1900.0, pick.meshHeight, 0.05)
        val surfaceAtZero = globe.geographicToCartesian(fromDegrees(F.CENTER_LAT), fromDegrees(F.CENTER_LON), 0.0, Vec3())
        assertEquals(1900.0 * 2.5, hit!!.distanceTo(surfaceAtZero), 0.1)
    }

    @Test
    fun meshDemMismatchIsRejected() {
        val pick = resolver.resolve(Position.fromDegrees(F.CENTER_LAT, F.CENTER_LON, 1700.0))
        assertTrue(pick is TerrainPick.InconsistentSurface)
        assertTrue(resolver.resolve(Position.fromDegrees(F.CENTER_LAT, F.CENTER_LON, 1880.0)) is TerrainPick.Ground)
    }

    /** Fixture-local ridge frame (metres across/along the ridge) to latitude/longitude, matching the fixture scale. */
    private fun ridgeFrame(across: Double, along: Double): Pair<Double, Double> {
        val a = Math.toRadians(30.0)
        val x = along * cos(a) - across * sin(a)
        val y = along * sin(a) + across * cos(a)
        return (F.CENTER_LAT + y / 111_132.0) to (F.CENTER_LON + x / (111_320.0 * cos(Math.toRadians(F.CENTER_LAT))))
    }

    private companion object {
        const val VERTS = 101
    }
}
