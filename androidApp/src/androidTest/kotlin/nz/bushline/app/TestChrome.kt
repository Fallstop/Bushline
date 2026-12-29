package nz.bushline.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.BushlineLayout
import nz.bushline.app.shell.LiveActions
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YoursActions
import nz.bushline.app.theme.AlidadeTheme
import nz.bushline.shared.plan.SavedRoute
import org.junit.Assert.assertTrue

/** What the chrome asked the app to do during a test. */
class Captured {
    var state: ShellState? = null
    var act: ShellActions? = null
    var inset = 0
    val routes = mutableListOf<SavedRoute>()
    var recordWalks = 0
    val starts = mutableListOf<nz.bushline.shared.tracking.SectionDefinition>()
    val commands = mutableListOf<nz.bushline.app.shell.MapCommand>()
}

/** The chrome over a plain box standing in for the map, so these run without GL or the real fixture. */
fun ComposeContentTestRule.launchChrome(
    initial: ShellState, live: LiveUi = LiveUi(), doc: DocSnapshot = TEST_DOC, window: DpSize? = null, fontScale: Float = 1f,
): Captured {
    val captured = Captured()
    setContent {
        var state by remember { mutableStateOf(initial) }
        captured.state = state
        val actions = ShellActions({ state = it(state) }, { captured.commands += it }, {}, LiveActions(recordWalk = { captured.recordWalks++ },
            startFollowing = { section, _, _ -> captured.starts += section },
            yours = YoursActions(saveRoute = { r, _, done -> captured.routes += r; done(nz.bushline.app.library.RouteSave.SAVED) })))
        captured.act = actions
        val density = Density(LocalDensity.current.density, fontScale)
        CompositionLocalProvider(LocalDensity provides density) { AlidadeTheme {
            Box(if (window != null) Modifier.size(window) else Modifier.fillMaxSize()) {
                BushlineLayout(state, actions, if (live.doc == null) live.copy(doc = doc) else live) { insets ->
                    captured.inset = insets.bottom
                    Box(Modifier.fillMaxSize().background(Color.LightGray))
                }
            }
        } }
    }
    return captured
}

/** The map has a camera once the ruler has a scale. */
fun ComposeTestRule.waitForMap(ms: Long = 30_000) = waitUntil(ms) {
    onAllNodes(hasContentDescription("Scale ruler", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
}

fun ComposeTestRule.assertTouchTargets() {
    val minPx = density.density * 47.5f
    // The panel handle is a full-width 30 dp strip; making it 48 dp tall would push every page down. It is held to its own size.
    val small = onAllNodes(hasClickAction() and !hasTestTag("grab")).fetchSemanticsNodes().filter { it.size.width < minPx || it.size.height < minPx }
        .map { (it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)).toString() + " " + it.size }
    assertTrue("Small targets: $small", small.isEmpty())
    onAllNodes(hasTestTag("grab")).fetchSemanticsNodes().forEach {
        assertTrue("Handle shrank: ${it.size}", it.size.height >= density.density * 29.5f && it.size.width >= minPx)
    }
}
