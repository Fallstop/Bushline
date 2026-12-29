package nz.bushline.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.GeoLink
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.MapLibreMap

/** The real map while a plan gets its second point: it moves only when one of the two ends is out of sight. */
@RunWith(AndroidJUnit4::class)
class PlanOnMapTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val hut = LatLon(-43.72, 170.06)

    companion object {
        private fun tiles() = ApplicationProvider.getApplicationContext<BushlineApplication>().graph.tiles
        @JvmStatic @BeforeClass fun offline() { tiles().offlineForTest = true }
        @JvmStatic @AfterClass fun restore() { tiles().offlineForTest = false }
    }

    private fun vm() = ViewModelProvider(rule.activity)[ShellViewModel::class.java]

    private fun shown(map: MapLibreMap, p: LatLon): Boolean {
        val (x, y) = ImageryProbe.screen(map, p.lat, p.lon)
        val view = RenderProbe.find(rule.activity.window.decorView)!!
        var pad = DoubleArray(4)
        ImageryProbe.onMain { pad = map.cameraPosition.padding ?: pad }
        return x >= pad[0] && x <= view.width - pad[2] && y >= pad[1] && y <= view.height - pad[3]
    }

    private val node get() = rule.onNode(SemanticsMatcher("the map") { n ->
        n.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == "Move centre up" }
    })

    /** As a finger does, so the map no longer holds on to the place that was opened. */
    private fun pan() {
        val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnIdle { actions.single { it.label == "Move centre up" }.action() }
    }

    private fun placeAtCentre() {
        node.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(10_000) { vm().state.value.plan?.points?.size == 2 && vm().planTaps.idle }
    }

    @Test fun aSecondPointFarFromTheFirstBringsBothEndsIntoSightAndANearOneLeavesTheMapStill() {
        rule.waitForMap()
        val map = ImageryProbe.settledMap(rule, rule.activity)
        rule.runOnUiThread { vm().update { it.home() }; vm().open(GeoLink.Pin(hut, "Mueller Hut")) }
        rule.onNode(hasText("Plan from here") and hasClickAction()).performClick()
        rule.waitUntil(10_000) { vm().state.value.plan?.points?.size == 1 }
        pan()
        ImageryProbe.move(rule.activity, map, -43.60, 170.30, 14.0)
        assertTrue(!shown(map, hut))
        rule.waitUntil(10_000) { vm().state.value.camera?.target?.let { Geodesy.distance(it, LatLon(-43.60, 170.30)) < 3_000 } == true }
        placeAtCentre()
        val far = vm().state.value.plan!!.points.last()
        assertTrue(Geodesy.distance(far, hut) > 15_000)
        rule.waitUntil(10_000) { shown(map, hut) && shown(map, far) }
        rule.waitUntil(10_000) { vm().state.value.plan!!.initialFit == null }

        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitUntil(5_000) { vm().state.value.plan!!.points.size == 1 }
        ImageryProbe.move(rule.activity, map, hut.lat + 0.01, hut.lon, 12.5)
        assertTrue(shown(map, hut))
        rule.waitForIdle()
        fun zoom(): Double { var z = 0.0; ImageryProbe.onMain { z = map.cameraPosition.zoom }; return z }
        placeAtCentre()
        rule.waitUntil(10_000) { vm().state.value.plan!!.initialFit == null }
        Thread.sleep(700)
        assertEquals(12.5, zoom(), 0.001)
        rule.runOnUiThread { vm().update { it.home() } }
    }
}
