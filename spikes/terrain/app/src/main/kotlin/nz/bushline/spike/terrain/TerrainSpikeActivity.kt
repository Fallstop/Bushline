package nz.bushline.spike.terrain

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import earth.worldwind.geom.AltitudeMode
import earth.worldwind.geom.Angle.Companion.degrees
import earth.worldwind.geom.Position
import earth.worldwind.globe.geoid.Geoid
import earth.worldwind.render.image.ImageSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nz.bushline.spike.terrain.fixture.SyntheticRidgeFixture
import nz.bushline.spike.terrain.pick.TerrainPick
import nz.bushline.spike.terrain.pick.TerrainPickResolver
import nz.bushline.spike.terrain.scene.DrapeFile
import nz.bushline.spike.terrain.scene.SpikeWorldWindow
import nz.bushline.spike.terrain.scene.TerrainScene

/** Engineering harness for the renderer spike; not product UI. */
class TerrainSpikeActivity : Activity() {
    lateinit var worldWindow: SpikeWorldWindow
        private set
    lateinit var resolver: TerrainPickResolver
        private set
    /** WorldWind's constructor-default geoid, kept only so tests can prove it was never loaded. */
    lateinit var replacedDefaultGeoid: Geoid
        private set
    private lateinit var status: TextView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val grid = SyntheticRidgeFixture.build()
        resolver = TerrainPickResolver(grid)
        worldWindow = SpikeWorldWindow(this)
        replacedDefaultGeoid = worldWindow.engine.globe.geoid
        val drape = ImageSource.fromFile(DrapeFile.ensure(filesDir.resolve("spike"), grid))
        TerrainScene.install(
            worldWindow.engine, grid, drape,
            listOf(SyntheticRidgeFixture.ROUTE),
            listOf(SyntheticRidgeFixture.SUMMIT, SyntheticRidgeFixture.VALLEY_HUT),
        )
        val engine = worldWindow.engine
        if (savedInstanceState?.let(::restoreCamera) != true) engine.cameraFromLookAt(TerrainScene.defaultLookAt(grid))

        status = TextView(this).apply {
            setBackgroundColor(0xB0000000.toInt())
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(16, 8, 16, 8)
            text = "SYNTHETIC FIXTURE — not real terrain. Tap to pick."
        }
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean { onTap(e.x, e.y); return false }
        })
        worldWindow.setOnTouchListener { _, event -> tap.onTouchEvent(event); false }
        setContentView(FrameLayout(this).apply {
            addView(worldWindow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        })
    }

    /** Terrain answer from the last drawn frame's CPU mesh, plus any feature id under the finger. */
    fun pickTerrain(x: Float, y: Float): TerrainPick {
        val hit = Position()
        val found = worldWindow.engine.pickTerrainPosition(x.toDouble(), y.toDouble(), hit)
        return resolver.resolve(if (found) hit else null)
    }

    private fun onTap(x: Float, y: Float) {
        val terrain = pickTerrain(x, y)
        scope.launch {
            val feature = worldWindow.pickAsync(x, y).await().topPickedObject?.userObject as? String
            status.text = "SYNTHETIC — ${describe(terrain)}${feature?.let { " | feature $it" } ?: ""}"
        }
    }

    private fun describe(pick: TerrainPick) = when (pick) {
        TerrainPick.Sky -> "sky (no ground)"
        is TerrainPick.OutsideCoverage -> "outside coverage"
        is TerrainPick.MissingTerrain -> "no elevation data here"
        is TerrainPick.InconsistentSurface -> "rejected: mesh/DEM mismatch"
        is TerrainPick.Ground -> "%.5f, %.5f  %.1f m (ellipsoidal)".format(
            pick.point.latitude, pick.point.longitude, pick.demHeight
        )
    }

    override fun onResume() {
        super.onResume()
        worldWindow.onResume()
    }

    override fun onPause() {
        worldWindow.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Saves the camera pose itself; a terrain-derived LookAt would drift with the rendered LOD. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val c = worldWindow.engine.camera
        outState.putDoubleArray(
            KEY_CAMERA,
            doubleArrayOf(
                c.position.latitude.inDegrees, c.position.longitude.inDegrees, c.position.altitude,
                c.heading.inDegrees, c.tilt.inDegrees, c.roll.inDegrees, c.altitudeMode.ordinal.toDouble(),
            ),
        )
    }

    private fun restoreCamera(state: Bundle): Boolean {
        val v = state.getDoubleArray(KEY_CAMERA)?.takeIf { it.size == 7 } ?: return false
        val mode = AltitudeMode.entries[v[6].toInt()]
        worldWindow.engine.camera.set(v[0].degrees, v[1].degrees, v[2], mode, v[3].degrees, v[4].degrees, v[5].degrees)
        return true
    }

    private companion object {
        const val KEY_CAMERA = "terrain-spike.camera"
    }
}
