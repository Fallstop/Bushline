package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YOUR_POSITION
import nz.bushline.app.shell.put
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** One button on a place starts a plan there, and the plan's own page says which end of it the place is. */
@RunWith(AndroidJUnit4::class)
class PlanFromPlaceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val hut = LatLon(-40.95, 173.05)
    private val road = LatLon(-40.93, 173.04)
    private val narrow = DpSize(320.dp, 680.dp)
    private val doc = TEST_DOC.copy(huts = DocFeatures.parseHuts("""{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H",
        "geometry":{"type":"Point","coordinates":[173.05,-40.95]},"properties":{"assetId":"H","name":"Test Hut","bunks":"20"}}]}"""))
    private val open = ShellState(camera = CameraReadout(hut, 13.0, 0.0, 9.5)).selectHut("doc:H")

    private fun located(at: LatLon, age: Long = 1) = LiveUi(
        location = LiveLocation(fix = PositionFix(at.lat, at.lon, ClockReading("b", 1_000_000_000, 1), "test", false, 5.0)),
        now = ClockReading("b", (1 + age) * 1_000_000_000, 1),
    )

    private fun press(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun find(coordinates: String, header: String) {
        rule.onNodeWithContentDescription("Find a point").performClick()
        rule.onNodeWithText(header).assertIsDisplayed()
        rule.onNodeWithTag("waypoint-search").performTextInput(coordinates)
        rule.onNode(hasText("Add ", substring = true) and hasClickAction()).performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun aPlaceIsTheStartAtOnceAndToPutsTheNextPointBeforeIt() {
        val c = rule.launchChrome(open, doc = doc, window = narrow)
        rule.onNodeWithText("Plan to here").assertDoesNotExist()
        press("Plan from here")
        assertEquals(Route.Plan, c.state!!.route)
        assertEquals(listOf(hut), c.state!!.plan!!.points)
        rule.onNode(hasText("From Test Hut")).assertIsDisplayed()
        rule.onNodeWithText("Tap the next point").assertIsDisplayed()
        rule.onNode(hasText("From") and hasClickAction()).assertIsSelected()
        rule.assertTouchTargets()
        press("To")
        rule.onNodeWithText("To Test Hut").assertIsDisplayed()
        rule.onNodeWithText("Tap the start").assertIsDisplayed()
        rule.onNode(hasText("From") and hasClickAction()).assertIsNotSelected()
        find("-40.93,173.04", "Choose a start")
        val plan = c.state!!.plan!!
        assertEquals(listOf(road, hut), plan.points)
        assertEquals(mapOf(1 to "Test Hut"), plan.pointNames)
        assertTrue(plan.follow)
        rule.onNodeWithTag("plan-end").assertDoesNotExist()
        // The two ends are fitted by the plan; centring on the new one would push the other off the map.
        assertTrue(c.commands.none { it is MapCommand.CenterOn })
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("To Test Hut").assertIsDisplayed()
        rule.onNodeWithContentDescription("More for route").performClick()
        rule.onNodeWithText("Redo").performClick()
        rule.waitForIdle()
        assertEquals(listOf(road, hut), c.state!!.plan!!.points)
    }

    @Test fun leavingThePlanReturnsToThePlace() {
        val c = rule.launchChrome(open, doc = doc, window = narrow)
        press("Plan from here")
        back()
        assertEquals(open.stack, c.state!!.stack)
        assertNull(c.state!!.plan)
        press("Plan from here")
        rule.onNodeWithContentDescription("Close plan").performClick()
        rule.waitForIdle()
        assertEquals(open.stack, c.state!!.stack)
        press("Plan from here")
        find("-40.93,173.04", "Add a point")
        assertEquals(listOf(hut, road), c.state!!.plan!!.points)
        back()
        assertEquals(Confirm.DiscardPlan, c.state!!.confirm)
        press("Discard")
        assertEquals(open.stack, c.state!!.stack)
        assertNull(c.state!!.plan)
    }

    @Test fun aPointFoundWhileMeasuringOrDrawingByHandIsBroughtOntoTheMap() {
        val c = rule.launchChrome(ShellState(), doc = doc, window = narrow)
        for (measuring in listOf(true, false)) {
            rule.runOnIdle { c.commands.clear(); c.act!!.update { it.home().startPlan(PlanDraft(measuring = measuring, follow = !measuring).put(hut)) } }
            find("-40.93,173.04", "Add a point")
            assertEquals(listOf(hut, road), c.state!!.plan!!.points)
            assertEquals("measuring $measuring", listOf(MapCommand.CenterOn(road.lat, road.lon)), c.commands.filterIsInstance<MapCommand.CenterOn>())
        }
    }

    @Test fun closeAsksAlsoWhileAnEarlierDraftWaits() {
        val earlier = PlanDraft().put(hut)
        val c = rule.launchChrome(ShellState().startPlan(PlanDraft().put(hut).put(road)).copy(interrupted = earlier), doc = doc, window = narrow)
        rule.onNodeWithText("Earlier draft").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close plan").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Discard this plan?").assertIsDisplayed()
        press("Keep drawing")
        rule.onNodeWithText("Earlier draft").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close plan").performClick()
        rule.waitForIdle()
        press("Discard")
        assertEquals(earlier.points, c.state!!.plan!!.points)
        assertNull(c.state!!.interrupted)
    }

    /** Pressed before the first page has slid away, which is then opened again as it stands. */
    @Test fun closingThePlanAtOnceGivesThePlaceItsOwnHeight() {
        val c = rule.launchChrome(open, doc = doc, window = narrow)
        rule.waitForIdle()
        fun top() = rule.onNodeWithTag("plate").fetchSemanticsNode().positionInRoot.y
        val before = top()
        rule.mainClock.autoAdvance = false
        rule.onNode(hasText("Plan from here") and hasClickAction()).performClick()
        rule.mainClock.advanceTimeBy(120)
        assertEquals(Route.Plan, c.state!!.route)
        rule.onNodeWithContentDescription("Close plan").performClick()
        rule.mainClock.advanceTimeBy(2_000)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(open.stack, c.state!!.stack)
        assertEquals(before, top(), 1f)
        rule.onNode(hasText("Plan from here") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun aNameTypedForThePlaceStaysItsOwnWhenTheStartGoesBeforeIt() {
        val c = rule.launchChrome(open, located(road), doc, narrow)
        press("Plan from here")
        press("To")
        c.act!!.update { it.copy(detent = Detent.Half) }
        rule.onNodeWithContentDescription("More for point 1").performScrollTo().performClick()
        press("Rename point")
        rule.onNodeWithContentDescription("New name for point 1").performTextInput("Old ")
        rule.runOnIdle { c.act!!.addPoint(road, "Road end", false) }
        rule.onNodeWithText("Name for point 2").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close plan").performClick()
        rule.onNodeWithText("Discard this plan?").assertIsDisplayed()
        press("Keep drawing")
        assertEquals(listOf(road, hut), c.state!!.plan!!.points)
        val names = c.state!!.plan!!.pointNames
        assertEquals("Road end", names[0])
        assertTrue(names[1], names[1]!!.contains("Old "))
    }

    @Test fun thePlaceItselfCannotBeTheOtherEnd() {
        val c = rule.launchChrome(open, doc = doc, window = narrow)
        press("Plan from here")
        press("To")
        rule.onNodeWithContentDescription("Find a point").performClick()
        rule.onNodeWithTag("waypoint-search").performTextInput("Test Hut")
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("Test Hut") and hasText("Here")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasText("Test Hut") and hasText("Here")).performClick()
        rule.onNodeWithText("Choose a different start.").assertIsDisplayed()
        assertEquals(Route.FindPoint, c.state!!.route)
        assertEquals(listOf(hut), c.state!!.plan!!.points)
    }

    @Test fun theFreshPositionIsOnePressAway() {
        val c = rule.launchChrome(open, located(road), doc, narrow)
        press("Plan from here")
        press("To")
        rule.assertTouchTargets()
        // The sheet grows upwards, so the switch does not move from under a finger when a position arrives.
        fun y(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().positionInRoot.y
        assertTrue(y(rule.onNode(hasText(YOUR_POSITION) and hasClickAction())) < y(rule.onNodeWithTag("plan-end")))
        press(YOUR_POSITION)
        assertEquals(listOf(road, hut), c.state!!.plan!!.points)
        assertEquals(mapOf(0 to YOUR_POSITION, 1 to "Test Hut"), c.state!!.plan!!.pointNames)
        rule.onNodeWithTag("plan-end").assertDoesNotExist()
    }

    @Test fun aStalePositionIsNotOffered() {
        rule.launchChrome(open, located(road, age = 60), doc, narrow)
        press("Plan from here")
        rule.onNodeWithText("From Test Hut").assertIsDisplayed()
        rule.onNodeWithText(YOUR_POSITION).assertDoesNotExist()
    }

    @Test fun aPlanFromYourPositionDoesNotOfferItAgain() {
        rule.launchChrome(ShellState(camera = open.camera).startPlan(PlanDraft().put(road, YOUR_POSITION)), located(hut), doc, narrow)
        rule.onNodeWithText("From your position").assertIsDisplayed()
        rule.onNode(hasText(YOUR_POSITION) and hasClickAction()).assertDoesNotExist()
    }

    @Test fun aMeasurementHasNoEnds() {
        rule.launchChrome(ShellState(camera = open.camera).startPlan(PlanDraft(measuring = true, follow = false).put(hut)), located(road), doc, narrow)
        rule.onNodeWithText("Measuring").assertIsDisplayed()
        rule.onNodeWithTag("plan-end").assertDoesNotExist()
        rule.onNodeWithText(YOUR_POSITION).assertDoesNotExist()
    }

    @Test fun withTheLargestTextOnANarrowPhoneEverythingIsStillInReach() {
        val c = rule.launchChrome(open, located(road), doc, narrow, fontScale = 2f)
        rule.onNode(hasText("Plan from here") and hasClickAction()).performScrollTo()
        press("Plan from here")
        rule.assertTouchTargets()
        rule.onNodeWithText("From Test Hut").assertIsDisplayed()
        rule.onNodeWithText("Tap the next point").assertIsDisplayed()
        rule.onNode(hasText("To") and hasClickAction()).assertIsDisplayed()
        press("To")
        press(YOUR_POSITION)
        assertEquals(listOf(road, hut), c.state!!.plan!!.points)
    }
}
