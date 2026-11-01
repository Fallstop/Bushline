package nz.bushline.app

import android.graphics.PointF
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/**
 * Checks the ruler against the renderer's own projection: the screen distance the ruler draws for
 * one major interval must cover that many metres of ground when unprojected by MapLibre.
 */
@RunWith(AndroidJUnit4::class)
class MapScaleTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun rulerIntervalMatchesProjectedGroundDistanceAndCrosshairSitsOnTarget() {
        rule.waitUntil(30_000) { rule.onAllNodesWithText("Inside").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        val mapView = findMapView(rule.activity.window.decorView)!!
        val map = awaitMap(mapView)
        val vm = ViewModelProvider(rule.activity)[ShellViewModel::class.java]
        val cross = rule.onNodeWithTag("crosshair", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
        var result: Measured? = null
        // Retry until the padding ease has settled so the crosshair and readout describe one camera.
        rule.waitUntil(10_000) {
            val step = rulerStepMetres() ?: return@waitUntil false
            result = onMain { measure(map, vm, step, cross.x, cross.y) }
            result!!.crosshairErrorPx < 3f
        }
        val r = result!!
        Log.i("MapScale", "pixelRatio ${mapView.pixelRatio}, mpp ${r.mpp}, step ${r.step} m over ${r.offsetPx} px, ground ${r.groundMetres} m")
        assertTrue("density must be non-unit for this check to discriminate", mapView.pixelRatio > 1.5f)
        assertEquals(rule.activity.resources.displayMetrics.density, mapView.pixelRatio, 1e-3f)
        assertEquals("ruler interval vs projected ground distance", r.step, r.groundMetres, r.step * 0.02)
    }

    private data class Measured(val mpp: Double, val step: Double, val offsetPx: Float, val groundMetres: Double, val crosshairErrorPx: Float)

    private fun measure(map: MapLibreMap, vm: ShellViewModel, step: Double, cx: Float, cy: Float): Measured {
        val camera = vm.state.value.camera!!
        val target = map.cameraPosition.target!!
        val p = map.projection.toScreenLocation(target)
        // The ruler draws one major interval over step / mpp physical pixels.
        val offset = (step / camera.metersPerPixel).toFloat()
        val a = map.projection.fromScreenLocation(PointF(p.x - offset / 2, p.y))
        val b = map.projection.fromScreenLocation(PointF(p.x + offset / 2, p.y))
        val ground = Geodesy.distance(LatLon(a.latitude, a.longitude), LatLon(b.latitude, b.longitude))
        return Measured(camera.metersPerPixel, step, offset, ground, hypot(p.x - cx, p.y - cy))
    }

    private fun rulerStepMetres(): Double? {
        val d = rule.onNodeWithTag("ruler", useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: return null
        val m = Regex("""every ([\d.]+) (m|km)""").find(d) ?: return null
        return m.groupValues[1].toDouble() * if (m.groupValues[2] == "km") 1000 else 1
    }

    private fun <T> onMain(block: () -> T): T {
        var out: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST") return out as T
    }

    private fun awaitMap(view: MapView): MapLibreMap {
        var map: MapLibreMap? = null
        val latch = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { view.getMapAsync { map = it; latch.countDown() } }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        return map!!
    }

    private fun findMapView(v: View): MapView? = when (v) {
        is MapView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findMapView(v.getChildAt(it)) }
        else -> null
    }
}
