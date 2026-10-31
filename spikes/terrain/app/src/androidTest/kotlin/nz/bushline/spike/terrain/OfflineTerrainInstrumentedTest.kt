package nz.bushline.spike.terrain

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import earth.worldwind.geom.AltitudeMode
import earth.worldwind.geom.Angle.Companion.degrees
import earth.worldwind.geom.Angle.Companion.fromDegrees
import earth.worldwind.geom.LookAt
import earth.worldwind.geom.Position
import earth.worldwind.globe.geoid.EGM96Geoid
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.spike.terrain.elevation.NoGeoid
import nz.bushline.spike.terrain.pick.TerrainPick
import nz.bushline.spike.terrain.fixture.SyntheticRidgeFixture as F
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class OfflineTerrainInstrumentedTest {
    private lateinit var scenario: ActivityScenario<TerrainSpikeActivity>

    @Before
    fun launch() {
        scenario = ActivityScenario.launch(TerrainSpikeActivity::class.java)
        scenario.awaitSettled()
    }

    @After
    fun close() = scenario.close()

    @Test
    fun packageHasNoNetworkPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val granted = context.checkSelfPermission(Manifest.permission.INTERNET)
        assertEquals(PackageManager.PERMISSION_DENIED, granted)
    }

    @Test
    fun sceneContainsOnlyLocalLayersAndCoverage() = scenario.onMain { activity ->
        val engine = activity.worldWindow.engine
        assertEquals(listOf("Local drape (synthetic)", "Canonical routes and POIs"), engine.layers.map { it.displayName })
        assertEquals(listOf(F.PROVENANCE.sourceId), engine.globe.elevationModel.map { it.displayName })
        assertSame(NoGeoid, engine.globe.geoid)
        assertEquals(1900.0, engine.globe.getElevation(fromDegrees(F.CENTER_LAT), fromDegrees(F.CENTER_LON)), 0.0)
    }

    @Test
    fun replacedDefaultGeoidWasNeverLoaded() {
        val replaced = scenario.onMain { it.replacedDefaultGeoid }
        assertTrue(replaced is EGM96Geoid)
        // Reflection on WorldWind 2.0.6's Android actual: `deltas` stays null until EGM96.dat is read.
        val field = EGM96Geoid::class.java.getDeclaredField("deltas").apply { isAccessible = true }
        assertEquals(null, field.get(replaced))
    }

    @Test
    fun defaultEgm96WouldShiftFixtureHeights() {
        // The slim experiment strips EGM96.dat; touching EGM96Geoid then crashes the process from GlobalScope.
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets.list("").orEmpty()
        assumeTrue("EGM96.dat stripped (-Pspike.slim=true)", "EGM96.dat" in assets)
        val probe = EGM96Geoid()
        val lat = fromDegrees(F.CENTER_LAT); val lon = fromDegrees(F.CENTER_LON)
        probe.getOffset(lat, lon)
        awaitTrue(10_000, "bundled EGM96 asset load") { abs(probe.getOffset(lat, lon)) > 0f }
        val n = probe.getOffset(lat, lon)
        Log.i(TAG, "EGM96 offset at synthetic fixture centre: $n m")
        assertTrue("EGM96 N=$n should be material", abs(n) > 1f)
    }

    @Test
    fun visibleRenderedPointPicksBackToItsLocation() {
        // Summit plus points on the camera side of the ridge (south-east), so none is occluded.
        val probes = listOf(F.CENTER_LAT to F.CENTER_LON, -45.02 to -149.98, -45.01 to -149.97, -45.0158 to -149.9615)
        for ((lat, lon) in probes) {
            val (screen, meshAltitude, pick) = scenario.onMain { a ->
                val (p, mesh) = checkNotNull(a.renderedSurfaceScreenPoint(lat, lon)) { "$lat,$lon not drawn" }
                Triple(p, mesh, a.pickTerrain(p.x.toFloat(), p.y.toFloat()))
            }
            val dem = F.build().sample(lat, lon)!!
            Log.i(TAG, "probe $lat,$lon screen=$screen mesh=$meshAltitude dem=$dem pick=$pick")
            val (w, h) = scenario.onMain { it.worldWindow.width to it.worldWindow.height }
            assertTrue("probe off screen: $screen", screen.x in 0.0..w.toDouble() && screen.y in 0.0..h.toDouble())
            assertTrue("$pick", pick is TerrainPick.Ground)
            pick as TerrainPick.Ground
            // One fixture post is ~39 m (longitude) x ~56 m (latitude); require the pick inside one post.
            assertEquals(lat, pick.point.latitude, 0.0005)
            assertEquals(lon, pick.point.longitude, 0.0005)
        }
    }

    @Test
    fun skyPickReturnsSky() {
        val sky = scenario.onMain { a -> a.pickTerrain(a.worldWindow.width / 2f, 2f) }
        assertEquals(TerrainPick.Sky, sky)
    }

    @Test
    fun nadirPickIntoHoleReportsMissingTerrain() {
        scenario.redrawWith { a ->
            a.worldWindow.engine.cameraFromLookAt(
                LookAt(
                    Position.fromDegrees(F.HOLE_PROBE.latitude, F.HOLE_PROBE.longitude, 0.0),
                    AltitudeMode.ABSOLUTE, 6000.0, 0.0.degrees, 0.0.degrees, 0.0.degrees,
                )
            )
        }
        val hole = scenario.onMain { a -> a.pickTerrain(a.worldWindow.width / 2f, a.worldWindow.height / 2f) }
        Log.i(TAG, "hole pick $hole")
        assertTrue("$hole", hole is TerrainPick.MissingTerrain)
    }

    @Test
    fun obliqueRayTowardHiddenHoleStopsAtRidge() {
        val pick = scenario.onMain { a ->
            val p = a.screenPointOf(F.HOLE_PROBE.latitude, F.HOLE_PROBE.longitude, 0.0)!!
            a.pickTerrain(p.x.toFloat(), p.y.toFloat())
        }
        Log.i(TAG, "occluded hole pick $pick")
        // From the default camera the ridge hides the hole floor; the first surface hit is the answer.
        assertTrue("$pick", pick is TerrainPick.Ground && pick.demHeight > 300f)
    }

    @Test
    fun featurePickReturnsCanonicalIds() {
        // pickAsync assembles its frame on the calling thread, so start it on the UI thread like a tap would.
        val deferred = scenario.onMain { a ->
            val (summit, _) = a.renderedSurfaceScreenPoint(F.CENTER_LAT, F.CENTER_LON)!!
            a.worldWindow.pickAsync(summit.x.toFloat(), summit.y.toFloat())
        }
        val picked = runBlocking { withTimeout(10_000) { deferred.await() } }
        Log.i(TAG, "feature pick $picked")
        assertEquals(F.SUMMIT.id, picked.topPickedObject?.userObject)
    }

    private companion object {
        const val TAG = "TerrainSpikeTest"
    }
}
