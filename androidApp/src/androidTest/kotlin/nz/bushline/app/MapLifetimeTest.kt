package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import nz.bushline.shared.geo.LatLon
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.emptyFlow
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.MapBridge
import nz.bushline.app.map.MapHost
import nz.bushline.app.map.MapInsets
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.mapOverlays
import nz.bushline.app.theme.AlidadeTheme
import nz.bushline.shared.doc.DocGuideFiles
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.Style
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class MapLifetimeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun accessibleMapCanZoomMoveAndPlaceAPoint() {
        val centre = AtomicReference<LatLon>()
        val picked = AtomicReference<LatLon>()
        val zoom = AtomicReference<Double>()
        val state = ShellState()
        rule.setContent {
            AlidadeTheme {
                MapHost(null, true, null, state.basemap, state.overlays, null, MapInsets(bottom = 350),
                    emptyFlow(), { c, _ -> centre.set(c.target); zoom.set(c.zoom) }, { picked.set(it.at) },
                    Modifier.fillMaxSize(), pointTaps = true, centreAction = "Place point at map centre")
            }
        }
        val node = rule.onNodeWithContentDescription("Map, overview only")
        rule.waitUntil(10_000) {
            zoom.get() != null && node.fetchSemanticsNode().config.contains(SemanticsActions.CustomActions)
        }
        fun perform(label: String) {
            val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            rule.runOnIdle { assertTrue(actions.single { it.label == label }.action()) }
        }
        val z = zoom.get()
        perform("Zoom in")
        rule.waitUntil(5_000) { zoom.get() > z + .8 }
        val before = centre.get()
        perform("Move centre right")
        rule.waitUntil(5_000) { centre.get() != before }
        node.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(5_000) { picked.get() != null }
        assertTrue(nz.bushline.shared.geo.Geodesy.distance(picked.get(), centre.get()) < 1)
    }

    @Test fun cachedStyleCannotInstallOverlaysAfterTheMapHasAnotherOwner() {
        val known = mutableStateOf(true)
        val state = ShellState()
        rule.setContent {
            AlidadeTheme {
                MapHost(null, known.value, null, state.basemap, state.overlays, null, MapInsets(bottom = 320),
                    emptyFlow(), { _, _ -> }, {}, Modifier.fillMaxSize())
            }
        }
        rule.waitUntil(15_000) { MapBridge.style.value != null && !MapBridge.restyling.value }
        val map = ImageryProbe.map(rule.activity)
        val first = rule.runOnIdle { checkNotNull(map.style) }
        rule.runOnIdle { assertNotNull(first.getSource("bl-plan")) }

        // The old map can draw while the host waits for release metadata.
        rule.runOnUiThread { known.value = false }
        rule.waitUntil(5000) { MapBridge.restyling.value }
        val takeover = AtomicReference<Style>()
        rule.runOnUiThread {
            map.setStyle(Style.Builder().fromJson("""{"version":8,"sources":{},"layers":[]}""")) {
                takeover.set(it)
            }
        }
        rule.waitUntil(10_000) { takeover.get() != null }
        rule.runOnUiThread {
            assertFalse(first.isFullyLoaded)
            known.value = true
        }
        rule.waitUntil(10_000) { !MapBridge.restyling.value }
        rule.runOnIdle {
            assertSame(takeover.get(), map.style)
            assertNull(takeover.get().getSource("bl-plan"))
        }
    }

    /** Async geometry can arrive after the frame command. Recreating the native map at
     * this point used to drop the camera request and show the last town behind the new walk. */
    @Test fun loadingAndDismissingAWalkKeepsTheSameNativeMap() {
        val file = File.createTempFile("map-walk", ".json", rule.activity.cacheDir)
        try {
            file.writeText("""{"features":[{"id":"doc-walk:1","geometry":{"type":"MultiLineString","coordinates":[[[173,-41],[173.2,-41.2]]]},"properties":{"kind":"walk","name":"Test ridge"}}]}""")
            val walk = DocGuideFiles.index(file.readBytes()).single()
            val guide = DocGuide(mapOf(walk.id to (file to walk)), listOf(walk), emptyMap(), "test", null, "")
            val live = LiveUi(guide = guide)
            val page = mutableStateOf(ShellState())
            val shown = AtomicBoolean(false)
            rule.setContent {
                AlidadeTheme {
                    val state = page.value
                    val data = mapOverlays(state, live, emptyList())
                    MapHost(null, true, null, state.basemap, state.overlays, null, MapInsets(),
                        emptyFlow(), { _, _ -> }, {}, Modifier.fillMaxSize(), live = data)
                    SideEffect { shown.set(data.shown != AlidadeStyle.EMPTY) }
                }
            }
            val before = rule.runOnIdle { RenderProbe.find(rule.activity.window.decorView) }
            assertNotNull(before)
            rule.runOnUiThread { page.value = page.value.open(Route.DocWalk(walk.id)) }
            rule.waitUntil(5000) { shown.get() }
            rule.runOnIdle { assertSame(before, RenderProbe.find(rule.activity.window.decorView)) }
            rule.runOnUiThread { page.value = page.value.back() }
            rule.waitUntil(5000) { !shown.get() }
            rule.runOnIdle { assertSame(before, RenderProbe.find(rule.activity.window.decorView)) }
        } finally { file.delete() }
    }
}
