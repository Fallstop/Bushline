package nz.bushline.spike.terrain

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import earth.worldwind.geom.Angle.Companion.degrees
import earth.worldwind.geom.Camera
import earth.worldwind.geom.LookAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LifecycleInstrumentedTest {
    @Test
    fun idleResumedViewStopsRendering() = ActivityScenario.launch(TerrainSpikeActivity::class.java).use { s ->
        s.awaitSettled()
        val before = s.onMain { it.worldWindow.assembledFrames.get() to it.worldWindow.drawnFrames.get() }
        SystemClock.sleep(2000)
        val after = s.onMain { it.worldWindow.assembledFrames.get() to it.worldWindow.drawnFrames.get() }
        Log.i(TAG, "idle 2 s: assembled ${before.first}->${after.first}, drawn ${before.second}->${after.second}")
        assertEquals("render-when-dirty view must not assemble frames while idle", before.first, after.first)
        assertEquals(before.second, after.second)
    }

    @Test
    fun stoppedActivityRendersNothingEvenWhenAsked() = ActivityScenario.launch(TerrainSpikeActivity::class.java).use { s ->
        s.awaitSettled()
        s.moveToState(Lifecycle.State.CREATED)
        val paused = s.onMain { it.worldWindow.assembledFrames.get() to it.worldWindow.drawnFrames.get() }
        repeat(5) {
            s.onMain { a ->
                a.worldWindow.engine.camera.heading = (it * 10.0).degrees
                a.worldWindow.requestRedraw()
            }
            SystemClock.sleep(200)
        }
        SystemClock.sleep(1000)
        val later = s.onMain { it.worldWindow.assembledFrames.get() to it.worldWindow.drawnFrames.get() }
        Log.i(TAG, "background: assembled ${paused.first}->${later.first}, drawn ${paused.second}->${later.second}")
        assertEquals(paused, later)

        s.moveToState(Lifecycle.State.RESUMED)
        awaitTrue(10_000, "frames after resume") { s.onMain { it.worldWindow.drawnFrames.get() } > later.second }
    }

    @Test
    fun recreationRestoresCamera() = ActivityScenario.launch(TerrainSpikeActivity::class.java).use { s ->
        s.awaitSettled()
        s.onMain { a ->
            val engine = a.worldWindow.engine
            val l = engine.cameraAsLookAt(LookAt())
            l.heading = 42.0.degrees
            l.range = 9000.0
            engine.cameraFromLookAt(l)
        }
        val before = s.onMain { Camera().copy(it.worldWindow.engine.camera) }
        s.recreate()
        s.awaitSettled()
        val after = s.onMain { Camera().copy(it.worldWindow.engine.camera) }
        Log.i(TAG, "camera before=${before.position} h=${before.heading} after=${after.position} h=${after.heading}")
        assertEquals(before.position.latitude.inDegrees, after.position.latitude.inDegrees, 1e-6)
        assertEquals(before.position.longitude.inDegrees, after.position.longitude.inDegrees, 1e-6)
        assertEquals(before.position.altitude, after.position.altitude, 0.5)
        assertEquals(before.heading.inDegrees, after.heading.inDegrees, 1e-3)
        assertEquals(before.tilt.inDegrees, after.tilt.inDegrees, 1e-3)
        assertTrue(s.onMain { it.worldWindow.engine.frameController.lastTerrains.isNotEmpty() })
    }

    private companion object {
        const val TAG = "TerrainSpikeTest"
    }
}
