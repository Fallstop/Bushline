package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.BushlineLayout
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveActions
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.LocationWhy
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YourKind
import nz.bushline.app.theme.AlidadeTheme
import nz.bushline.app.tileapi.NetStatus
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tileapi.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FirstRunTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val camera = CameraReadout(LatLon(-40.95, 173.05), 13.0, 0.0, 9.5)
    private val release = VerifiedRelease(Release("r1", "2026-11-02T18:35:20Z", emptyList(), emptyList()), emptyList(), ByteArray(0))
    private var state: ShellState? = null
    private var asked = 0
    private var mapTop = 0

    private fun launch(initial: ShellState, live: LiveUi, fontScale: Float? = null) {
        rule.setContent {
            var s by remember { mutableStateOf(initial) }
            state = s
            val actions = ShellActions({ s = it(s) }, {}, {}, LiveActions(allowLocation = { asked++ }, declineLocation = { s = s.back() }))
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale ?: d.fontScale)) {
                AlidadeTheme {
                    BushlineLayout(s, actions, live.copy(doc = TEST_DOC)) { insets ->
                        mapTop = insets.top
                        Box(Modifier.fillMaxSize().background(Color.LightGray))
                    }
                }
            }
        }
    }

    @Test fun welcomeLeadsToTheStartsAndAwayForGood() {
        launch(ShellState(camera = camera).open(Route.Welcome), LiveUi(release = release))
        rule.onNodeWithText("Kia ora, welcome to Bushline").assertIsDisplayed()
        rule.onNodeWithText("Download an area for a trip").assertIsDisplayed()
        rule.onNodeWithText("Explore the map").assertIsDisplayed()
        rule.onNodeWithTag("grab").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("Areas you download").performScrollTo().assertIsDisplayed()
        rule.assertTouchTargets()
        rule.onNodeWithText("Find a place").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf(Route.Home), state!!.stack)
        rule.onNodeWithTag("search").assertIsFocused()
    }

    @Test fun welcomeWithoutAMapSaysWhyAndWaits() {
        launch(ShellState(camera = camera).open(Route.Welcome), LiveUi(net = NetStatus(online = false)))
        rule.onNodeWithText("You're offline").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Internet settings").assertIsDisplayed()
        assertTrue(countText("Find a place") == 0)
    }

    @Test fun locationIsExplainedBeforeAndroidAsks() {
        val base = ShellState(camera = camera).open(Route.LocationAsk(LocationWhy.Position))
        launch(base, LiveUi(release = release))
        rule.onNodeWithText("Show where you are").assertIsDisplayed()
        rule.onNodeWithTag("location-allow").assertIsDisplayed().performClick()
        assertEquals(1, asked)
        rule.assertTouchTargets()
        rule.onNodeWithText("Not now").performClick()
        rule.waitForIdle()
        assertEquals(listOf(Route.Home), state!!.stack)
    }

    @Test fun approximateLocationOffersTheUpgrade() {
        launch(ShellState(camera = camera).open(Route.LocationAsk(LocationWhy.Position)),
            LiveUi(location = LiveLocation(access = LocationAccess.APPROXIMATE), release = release))
        rule.onNodeWithText("Allow precise").assertIsDisplayed()
        rule.onNodeWithText("Change to precise location", substring = true).assertIsDisplayed()
    }

    @Test fun refusedOrApproximateLocationSaysWhatToDo() {
        launch(ShellState(camera = camera).open(Route.LocationAsk(LocationWhy.Record)),
            LiveUi(location = LiveLocation(access = LocationAccess.APPROXIMATE), locationBlocked = true, release = release))
        rule.onNodeWithText("Record your walk").assertIsDisplayed()
        rule.onNodeWithText("Open settings").assertIsDisplayed()
        rule.onNodeWithText("Use precise location", substring = true).assertIsDisplayed()
    }

    @Test fun offlineSlipOpensOfflineMaps() {
        launch(ShellState(camera = camera), LiveUi(release = release, net = NetStatus(online = false)))
        val status = rule.onNodeWithTag("map-status").assertIsDisplayed()
        val bottom = status.fetchSemanticsNode().boundsInRoot.bottom
        rule.runOnIdle { assertTrue("Map fit starts at $mapTop, under the notice at $bottom", mapTop + 1 >= bottom) }
        status.performClick()
        rule.waitForIdle()
        assertEquals(Route.Offline, state!!.route)
    }

    @Test fun twiceTheTextStillFitsAList() {
        val pts = listOf(LatLon(-40.956, 173.057), LatLon(-40.916, 173.048))
        val route = SavedRoute("r1", "Anchorage to Bark Bay", pts.map(Pt::of), RoutePlanner.legs(pts, null), 10, 10)
        launch(ShellState(camera = camera).showYours(YourKind.Routes).copy(detent = Detent.Full), LiveUi(yours = LibraryFile(routes = listOf(route))), fontScale = 2f)
        val search = rule.onNodeWithTag("list-search").fetchSemanticsNode().boundsInRoot.width
        assertTrue("search field squeezed to $search px", search >= with(rule.density) { 200.dp.toPx() })
        rule.onNodeWithText("Import GPX").assertIsDisplayed()
        rule.onNodeWithText("Anchorage to Bark Bay").assertIsDisplayed()
        rule.assertTouchTargets()
    }

    private fun countText(t: String) = rule.onAllNodes(androidx.compose.ui.test.hasText(t), useUnmergedTree = true).fetchSemanticsNodes().size
}
