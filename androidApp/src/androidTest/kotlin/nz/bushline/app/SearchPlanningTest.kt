package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.put
import nz.bushline.app.shell.ShellState
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.search.Gazetteer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the same search in the home sheet and in the route editor, without a connection. */
@RunWith(AndroidJUnit4::class)
class SearchPlanningTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val town = LatLon(-39.93, 175.05)
    private val index = Gazetteer.build(
        """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[175.05,-39.93]},
          "properties":{"name":"Whanganui","official":true,"geom":"point","type":"City","alt":[{"name":"Wanganui"}]}}]}""".encodeToByteArray(), 1)
    private fun launch() = rule.launchChrome(
        ShellState(camera = CameraReadout(town, 13.2, 0.0, 9.5), detent = Detent.Full),
        LiveUi(places = nz.bushline.app.search.PlaceCatalog("test", "NZGB", index)), window = DpSize(320.dp, 680.dp),
    )

    private fun choose(text: String) {
        rule.waitUntil(5000) { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(text).performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun aliasOpensANamedPointAndBackKeepsTheQuery() {
        val c = launch()
        rule.onNodeWithTag("search").performTextInput("Wanganui")
        rule.onNodeWithTag("search-Places").performScrollTo().performClick()
        choose("Whanganui")
        val pin = c.state!!.route as Route.Pin
        assertEquals("Wanganui", pin.place?.matchedAlias)
        assertEquals(town, pin.at)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(Route.Home, c.state!!.route)
        assertEquals("Wanganui", c.state!!.query)
        rule.onNodeWithTag("search").assertIsDisplayed()
    }

    private fun add(query: String, text: String) {
        rule.onNodeWithContentDescription("Find a point").performClick()
        rule.onNodeWithTag("waypoint-search").performTextInput(query)
        choose(text)
    }

    @Test fun destinationFirstUsesOrdinaryRoadLegsAndKeepsTheDestinationLabel() {
        val c = launch()
        rule.onNodeWithTag("search").performTextInput("Wanganui")
        choose("Whanganui")
        choose("Plan to here")
        assertEquals(Route.PlanTo(town, "Whanganui"), c.state!!.route)
        rule.onNodeWithTag("start-search").performTextInput("-39.92,175.04")
        choose("From -39.920000, 175.040000")
        val plan = c.state!!.plan!!
        assertEquals(Route.Plan, c.state!!.route)
        assertEquals(listOf(LatLon(-39.92, 175.04), town), plan.points)
        assertEquals("Whanganui", plan.pointNames[1])
        assertTrue(plan.follow)
        rule.assertTouchTargets()
    }

    @Test fun cancellingAStartDoesNotReplaceTheDestinationOrCreateADraft() {
        val c = launch()
        rule.onNodeWithTag("search").performTextInput("Wanganui")
        choose("Whanganui")
        choose("Plan to here")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertTrue(c.state!!.route is Route.Pin)
        assertNull(c.state!!.plan)
        choose("Plan from here")
        assertEquals(listOf(town), c.state!!.plan!!.points)
    }

    @Test fun searchAddsNamedPointsAndUndoRedoPreserveThemOnANarrowPhone() {
        val c = launch()
        rule.onNodeWithText("Plan a route").performClick()
        add("wanganui", "Whanganui")
        assertEquals(Route.Plan, c.state!!.route)
        assertTrue(c.state!!.plan!!.follow)
        assertEquals(mapOf(0 to "Whanganui"), c.state!!.plan!!.pointNames)
        add("-39.92,175.05", "Add -39.920000, 175.050000")
        assertEquals(listOf(town, LatLon(-39.92, 175.05)), c.state!!.plan!!.points)
        rule.assertTouchTargets()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        assertEquals(listOf(town), c.state!!.plan!!.points)
        rule.onNodeWithContentDescription("More for route").performClick()
        rule.onNodeWithText("Redo").performClick()
        rule.waitForIdle()
        assertEquals(2, c.state!!.plan!!.points.size)
        rule.onNodeWithText("Save route").performClick()
        rule.waitUntil(5000) { c.routes.isNotEmpty() }
        assertEquals("Whanganui", c.routes.single().pointNames[0])
    }

    @Test fun oneLegCanBeStraightAndANamedWaypointSurvivesSaving() {
        val draft = nz.bushline.app.shell.PlanDraft().put(town, "Whanganui")
            .put(LatLon(-39.92, 175.05)).put(LatLon(-39.90, 175.03))
            .copy(editing = nz.bushline.app.shell.PointEdit(1))
        val c = rule.launchChrome(ShellState(camera = CameraReadout(town, 13.2, 0.0, 9.5)).startPlan(draft),
            window = DpSize(320.dp, 680.dp))
        rule.onNodeWithContentDescription("More for selected point").performClick()
        rule.onNodeWithText("Name point").performClick()
        rule.onNodeWithContentDescription("New name for point 2").performTextInput("River")
        rule.onNodeWithContentDescription("Save name").performClick()
        rule.waitForIdle()
        assertEquals("River", c.state!!.plan!!.pointNames[1])
        rule.onNodeWithContentDescription("More for route").performClick()
        rule.onNodeWithText("Name route").performClick()
        rule.onNodeWithContentDescription("New name for route").performTextInput("Riverside")
        rule.onNodeWithContentDescription("Save name").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("More for point 2").performScrollTo().performClick()
        rule.onNodeWithText("Straight from point 1").performClick()
        rule.waitForIdle()
        assertTrue(c.state!!.plan!!.follow)
        assertEquals(mapOf(0 to false), c.state!!.plan!!.legModes)
        rule.onNodeWithText("Save route").performScrollTo().performClick()
        rule.waitUntil(5000) { c.routes.isNotEmpty() }
        val saved = c.routes.single()
        assertEquals("River", saved.pointNames[1])
        assertEquals("Riverside", saved.name)
        assertEquals(mapOf(0 to false), saved.legModes)
    }

    @Test fun inspectingTheProfileKeepsTheDrawingAndReturnsToIt() {
        val draft = nz.bushline.app.shell.PlanDraft().put(town, "Whanganui")
            .put(LatLon(-39.92, 175.05)).put(LatLon(-39.90, 175.03))
        val c = rule.launchChrome(ShellState(camera = CameraReadout(town, 13.2, 0.0, 9.5))
            .startPlan(draft).copy(detent = Detent.Half), window = DpSize(320.dp, 680.dp))
        rule.onNodeWithTag("plan-elevation").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Route profile").assertIsDisplayed()
        assertEquals(Route.PlanProfile, c.state!!.route)
        assertEquals(draft, c.state!!.plan)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("plan-summary").assertIsDisplayed()
        assertEquals(Route.Plan, c.state!!.route)
        assertEquals(draft, c.state!!.plan)
    }

    @Test fun closingAStraightMeasurementAddsAreaAndPreservesTheLastBearingAndUndo() {
        val plan = nz.bushline.app.shell.PlanDraft(measuring = true, follow = false)
            .put(town).put(LatLon(-39.92, 175.05)).put(LatLon(-39.92, 175.06))
        val c = rule.launchChrome(ShellState(camera = CameraReadout(town, 13.2, 0.0, 9.5)).startPlan(plan),
            window = DpSize(320.dp, 680.dp))
        rule.onNodeWithTag("measure-area").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Area ≈ ", substring = true).assertIsDisplayed()
        rule.onNodeWithText("° true", substring = true).assertIsDisplayed()
        assertEquals(plan.points + town, c.state!!.plan!!.points)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("measure-area").assertIsDisplayed()
        assertEquals(plan.points, c.state!!.plan!!.points)
        assertTrue(c.routes.isEmpty())
    }

    @Test fun tappingTheRulerStartsStraightAndShowsTheTrueBearing() {
        val c = launch()
        rule.onNodeWithTag("grab").performTouchInput { click() }
        rule.waitForIdle()
        assertTrue(c.state!!.plan!!.measuring)
        assertFalse(c.state!!.plan!!.follow)
        add("whang", "Whanganui")
        add("-39.92,175.05", "Add -39.920000, 175.050000")
        rule.onNodeWithText("° true", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Keep as route").assertIsDisplayed()
        rule.onNodeWithContentDescription("Stop measuring").performClick()
        rule.waitForIdle()
        assertEquals(Route.Home, c.state!!.route)
        assertTrue(c.routes.isEmpty())
    }
}
