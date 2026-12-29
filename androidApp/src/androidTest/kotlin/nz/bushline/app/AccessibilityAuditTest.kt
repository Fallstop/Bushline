package nz.bushline.app

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.LocationWhy
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YourKind
import nz.bushline.app.shell.put
import nz.bushline.app.shell.setArriving
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tileapi.Release
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Walks the merged semantics tree TalkBack reads, page by page: every control has a name, nothing is
 * read twice, and each page has a heading to jump to. The reading order goes to logcat (tag
 * BushlineA11y) for docs/accessibility.md.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityAuditTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val camera = CameraReadout(LatLon(-40.95, 173.05), 13.0, 0.0, 9.5)
    private val release = VerifiedRelease(Release("r1", "2026-11-02T18:35:20Z", emptyList(), emptyList()), emptyList(), ByteArray(0))
    private val pts = listOf(LatLon(-40.956, 173.057), LatLon(-40.916, 173.048))
    private val route = SavedRoute("r1", "Anchorage to Bark Bay", pts.map(Pt::of), RoutePlanner.legs(pts, null), 10, 10)
    private val doc = TEST_DOC.copy(huts = DocFeatures.parseHuts("""{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H",
        "geometry":{"type":"Point","coordinates":[173.05,-40.95]},"properties":{"assetId":"H","name":"Test Hut","bunks":"20"}}]}"""))
    private val live = LiveUi(release = release, doc = doc,
        location = nz.bushline.app.tracking.LiveLocation(fix = PositionFix(-40.93, 173.05, ClockReading("b", 1_000_000_000, 1), "test", false, 5.0)),
        now = ClockReading("b", 2_000_000_000, 1),
        yours = LibraryFile(routes = listOf(route), places = listOf(SavedPlace("p1", "Swim stop", Pt(-40.953, 173.064), createdMillis = 20))))

    private val pages = listOf(
        "Home" to ShellState(camera = camera),
        "Welcome" to ShellState(camera = camera).open(Route.Welcome),
        "Location question" to ShellState(camera = camera).open(Route.LocationAsk(LocationWhy.Record)),
        "Library" to ShellState(camera = camera).open(Route.Library).copy(detent = Detent.Full),
        "Routes list" to ShellState(camera = camera).showYours(YourKind.Routes).copy(detent = Detent.Full),
        "Route" to ShellState(camera = camera).open(Route.SavedRoute("r1")).copy(detent = Detent.Full),
        "Layers" to ShellState(camera = camera).open(Route.Layers).copy(detent = Detent.Full),
        "Area chooser" to ShellState(camera = camera).open(Route.Offline).open(Route.NewArea).copy(detent = Detent.Full),
        "Hut" to ShellState(camera = camera).selectHut("doc:H").copy(detent = Detent.Full),
        "Plan" to ShellState(camera = camera).startPlan(PlanDraft(points = pts)),
        "Plan from a hut" to ShellState(camera = camera).startPlan(PlanDraft().put(pts[0], "Test Hut")).copy(detent = Detent.Full),
        "Plan to a hut" to ShellState(camera = camera).startPlan(PlanDraft().put(pts[0], "Test Hut").setArriving(true)),
    )

    @Test fun everyPageNamesItsControlsOnceAndHasAHeading() {
        val problems = mutableListOf<String>()
        val shown = androidx.compose.runtime.mutableStateOf(pages.first().second)
        val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
        rule.setContent {
            val actions = nz.bushline.app.shell.ShellActions({ shown.value = it(shown.value) }, {}, {})
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale.floatValue)) {
                nz.bushline.app.theme.AlidadeTheme {
                    nz.bushline.app.shell.BushlineLayout(shown.value, actions, live) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize())
                    }
                }
            }
        }
        // Large text changes which rows stack and merge, so each page is walked at 100% and at 200%.
        for (fontScale in listOf(1f, 2f)) for ((page, state) in pages) {
            val name = if (fontScale == 1f) page else "$page at 200%"
            rule.runOnUiThread { shown.value = state; scale.floatValue = fontScale }
            rule.waitForIdle()
            val nodes = rule.onRoot().fetchSemanticsNode().let(::flatten)
            Log.i(TAG, "== $name")
            var heading = false
            for (n in nodes) {
                val c = n.config
                val desc = c.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
                val text = c.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
                val click = c.getOrNull(SemanticsActions.OnClick)
                if (c.contains(SemanticsProperties.Heading)) heading = true
                if (desc.isEmpty() && text.isEmpty() && click == null) continue
                val state = c.getOrNull(SemanticsProperties.StateDescription)
                Log.i(TAG, listOfNotNull(desc.ifEmpty { null }, text.ifEmpty { null }, state, click?.let { "button" + (it.label?.let { l -> ", $l" } ?: "") })
                    .joinToString(" | "))
                if (click != null && desc.isBlank() && text.isBlank()) problems += "$name: unlabelled control at ${n.boundsInRoot}"
                if (desc.isNotEmpty() && text.isNotEmpty() && desc.contains(text.trim())) problems += "$name: read twice: \"$desc\" + \"$text\""
            }
            if (!heading) problems += "$name: no heading"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** The merged tree in composition order, which is close to but not exactly TalkBack's geometric order. */
    private fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onRoot() = onNode(androidx.compose.ui.test.isRoot())

    private companion object { const val TAG = "BushlineA11y" }
}
