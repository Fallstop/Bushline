package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.BushlineLayout
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.AlidadeTheme
import nz.bushline.app.tracking.LiveCompass
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.app.tracking.OrientationState
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.app.tracking.TrueNorth
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.*
import org.junit.Assert.assertTrue
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Live chrome with stand-in state (test-only fixes and snapshots): nothing here reaches a sensor. */
@RunWith(AndroidJUnit4::class)
class LiveChromeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val camera = CameraReadout(LatLon(-40.97, 173.05), 13.2, 0.0, 9.5)
    private val now = ClockReading("test-boot", 500_000_000_000, 1)
    private fun fix(ageSeconds: Long) = PositionFix(-40.96, 173.055, now.copy(elapsedNanos = now.elapsedNanos - ageSeconds * 1_000_000_000),
        "test", false, 6.0, Height(41.0, HeightDatum.WGS84_ELLIPSOID), 9.0, bearingDegreesTrue = 88.0)
    private val section = SectionChoice.definition(TEST_DOC.tracks.single(), "r", SectionDraft("doc:M", partIndex = 0))
    private val full = ShellState(camera = camera, detent = Detent.Full)

    private fun recording(status: ProjectionStatus?, fixAge: Long, state: SessionState = SessionState.ACTIVE) = RecordingUi(
        "s", "Two Part Track (part 1)", state, section, status,
        ProgressCandidate(300.0, 300.0, section.endMetres - 300, 3.0, 0, 0.3, -40.96, 173.054, null), fix(fixAge),
        fixCount = 4,
    )

    @Test fun followStripSaysStaleInsteadOfOnSectionAndKeepsHeightsHonest() {
        val live = LiveUi(LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(45), demands = setOf(LocationDemand.RECORDING)),
            recording = recording(ProjectionStatus.MATCHED, fixAge = 45), now = now)
        rule.launchChrome(full, live)
        rule.onNodeWithText("No recent position", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("last matched · 300 m of", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause recording").assertIsDisplayed()
        // Terrain comes from the map's elevation layer now; whichever state it reaches, it never claims sea level from GNSS.
        rule.onNode(hasText("Elevation") and isHeading()).performScrollTo().assertIsDisplayed()
        assertTrue(rule.onAllNodes(hasText("above sea level", substring = true)).fetchSemanticsNodes().isEmpty())
        // The strip says how old the position is; sensor detail lives on the Position page.
        rule.onNodeWithText("45 s ago, within 6 m", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("map's DOC data stops part-way", substring = true).performScrollTo().assertIsDisplayed()
        rule.assertTouchTargets()
        rule.onNode(hasText("End walk") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("End this walk?", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun offRouteNeverClaimsProgressIsCurrent() {
        rule.launchChrome(ShellState(camera = camera), LiveUi(recording = recording(ProjectionStatus.OFF_ROUTE, 2), now = now))
        rule.onNodeWithText("Off route", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Off route. last matched", substring = true).assertIsDisplayed()
    }

    @Test fun offlineMapsSayWhatTheBuildCanDownloadAndWhatIsKept() {
        val graph = (androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BushlineApplication).graph
        rule.launchChrome(full.open(Route.Offline).copy(detent = Detent.Full))
        rule.waitUntil(10_000) { !graph.offline.state.value.opening }
        if (graph.offline.state.value.configured) rule.onNode(hasText("Download an area") and hasClickAction()).assertIsDisplayed()
        else rule.onNodeWithText("This build has no map server", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Storage").performScrollTo().assertIsDisplayed()
        // The storage rule speaks as one node: what Bushline keeps, then the free space.
        rule.onNodeWithContentDescription("free.", substring = true).performScrollTo().assertIsDisplayed()
        rule.assertTouchTargets()
    }

    @Test fun choosingAnAreaFramesTheViewWithFourResizeCorners() {
        rule.launchChrome(ShellState(camera = camera).open(Route.NewArea))
        rule.onNodeWithContentDescription("Area to download", substring = true).assertIsDisplayed()
        listOf("top left", "top right", "bottom right", "bottom left").forEach {
            rule.onNodeWithContentDescription("Resize area, $it corner").assertIsDisplayed()
        }
        rule.onNodeWithText("Download an area").assertIsDisplayed()
        rule.assertTouchTargets()
    }

    @Test fun positionShowsSatellitesUsedAndConstellations() {
        val sats = listOf(
            SatelliteSnapshot(5, "GPS", true, 45.0, 60.0, 38.0, null),
            SatelliteSnapshot(12, "GALILEO", true, 200.0, 20.0, 30.0, 1.57542e9),
            SatelliteSnapshot(7, "GLONASS", false, null, null, null, null),
        )
        val live = LiveUi(LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(1), gnss = GnssSnapshot(now, sats),
            diagnosticsAvailable = true, demands = setOf(LocationDemand.SKY)), now = now)
        rule.launchChrome(full.open(Route.Position).copy(detent = Detent.Full), live)
        rule.onNodeWithText("2/3").assertIsDisplayed()
        val plot = rule.onNodeWithContentDescription("Sky plot: 2 satellites with positions, 2 used in the fix").performScrollTo()
        val b = plot.fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("plot $b outside window $root", b.top >= root.top && b.bottom <= root.bottom)
        rule.onNodeWithText("Galileo 1/1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("GLONASS 0/1").performScrollTo().assertIsDisplayed()
        rule.assertTouchTargets()
    }

    @Test fun compassSharesTheTrueNorthTapeAndCorrectsForDeclination() {
        val reading = OrientationSnapshot(now, 68.4, 0.0, 0.0, HeadingAccuracy.MEDIUM, 12.0, ScreenRotation.ROTATION_0)
        val expected = TrueNorth.of(reading, LatLon(-41.0, 173.1))!!
        assertTrue("NZ declination is easterly", expected.declination in 18.0..28.0)
        rule.launchChrome(ShellState(camera = camera.copy(bearing = 30.0), headingUp = true),
            LiveUi(compass = LiveCompass(OrientationState.LISTENING, reading), now = now))
        rule.onNode(androidx.compose.ui.test.hasTestTag("bezel")).assert(SemanticsMatcher("map then heading") { n ->
            val d = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
            val shown = Regex("Phone points (\\d+) degrees, [a-z-]+ true\\.").find(d)?.groupValues?.get(1)?.toDouble()
            d.startsWith("Compass. Map faces 30 degrees, north-east true.") && shown != null && kotlin.math.abs(shown - expected.degrees) <= 1.5
        })
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Heading up")).assert(
            SemanticsMatcher("compass button") { n -> n.config.getOrNull(SemanticsActions.OnClick)?.label == "return to north up" })
    }

    @Test fun exploringKeepsTheTapeAndTheCompassButtonReturnsARotatedMapToNorth() {
        rule.launchChrome(ShellState(camera = camera.copy(bearing = 30.0)), LiveUi(now = now))
        rule.onNode(androidx.compose.ui.test.hasTestTag("bezel")).assertExists()
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Map rotated to 30 degrees, north-east")).assert(
            SemanticsMatcher("compass button") { n -> n.config.getOrNull(SemanticsActions.OnClick)?.label == "return to north up" })
    }

    @Test fun followIsOneStartWithTheOtherWayAndPiecesSecondary() {
        val c = rule.launchChrome(ShellState(camera = camera).follow("doc:M").copy(detent = Detent.Full), LiveUi(now = now))
        rule.onNodeWithText("Follow").assertIsDisplayed()
        rule.onNode(hasText("Start walk") and hasClickAction()).assertIsDisplayed()
        rule.onNodeWithText("from the west end to the east end", substring = true).assertIsDisplayed()
        rule.onNode(hasText("Other way") and hasClickAction()).performClick()
        rule.onNodeWithText("from the east end to the west end", substring = true).assertIsDisplayed()
        rule.onNodeWithText("separate pieces", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNode(hasText("Piece 2") and hasClickAction()).performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(c.state!!.draft!!.partIndex == 1)
        rule.onNodeWithText("stops part-way", substring = true).performScrollTo().assertIsDisplayed()
        // The stretch slider waits behind its row until asked for.
        rule.onNodeWithTag("part-of-the-way").performScrollTo().performClick()
        rule.onNodeWithText("Left is where you start", substring = true).performScrollTo().assertIsDisplayed()
        rule.assertTouchTargets()
    }

    @Test fun savedRouteCanBeFollowedEditedAndShared() {
        val pts = listOf(LatLon(-40.96, 173.05), LatLon(-40.96, 173.06))
        val r = SavedRoute("r1", "Ridge loop", pts.map(Pt::of), RoutePlanner.legs(pts, null), 1, 1)
        rule.launchChrome(full.open(Route.SavedRoute("r1")).copy(detent = Detent.Full), LiveUi(yours = LibraryFile(routes = listOf(r))))
        rule.onNodeWithText("Ridge loop").assertIsDisplayed()
        rule.onNode(hasText("Follow") and hasClickAction()).assertIsDisplayed()
        rule.onNode(hasText("Edit") and hasClickAction()).assertIsDisplayed()
        rule.onNodeWithContentDescription("Share Ridge loop as GPX").assertIsDisplayed()
        rule.onNodeWithText("with no track", substring = true).assertIsDisplayed()
    }

    @Test fun aWalkWithNoRouteShowsDistanceTimeAndFreshnessButNoRouteProgress() {
        val started = now.copy(elapsedNanos = now.elapsedNanos - 5 * 60 * 1_000_000_000L)
        val walk = RecordingUi("w", "Walk near Test Hut", SessionState.ACTIVE, null, lastFix = fix(3), fixCount = 40, started = started,
            walkedMetres = 1240.0, trail = listOf(listOf(LatLon(-40.96, 173.05), LatLon(-40.96, 173.055))))
        val live = LiveUi(LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(3), demands = setOf(LocationDemand.RECORDING)),
            recording = walk, now = now)
        rule.launchChrome(full, live)
        rule.onNodeWithText("Recording", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Walk near Test Hut. Recording. 1.24 km walked in 5 min.").assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause recording").assertIsDisplayed()
        rule.onNodeWithText("3 s ago, within 6 m", substring = true).performScrollTo().assertIsDisplayed()
        // Nothing to be on or off: no distance left, no route status, no profile of a line that isn't there.
        for (word in listOf("left", "Off route", "On the track", "along the", "Elevation")) {
            assertTrue(word, rule.onAllNodes(hasText(word, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        }
        rule.assertTouchTargets()
        rule.onNode(hasText("End walk") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("End this walk?", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun aStaleWalkSaysSoAndKeepsItsDistance() {
        val walk = RecordingUi("w", "Walk, Tue 10 Nov", SessionState.ACTIVE, null, lastFix = fix(45), fixCount = 4, walkedMetres = 300.0)
        rule.launchChrome(ShellState(camera = camera), LiveUi(recording = walk, now = now))
        rule.onNodeWithText("No recent position", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("300 m", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun recordingCanStartFromTheWalksList() {
        val c = rule.launchChrome(full.showYours(nz.bushline.app.shell.YourKind.Walks), LiveUi(now = now))
        rule.onNodeWithText("Tap Record a walk", substring = true).assertIsDisplayed()
        rule.onNode(hasText("Record a walk") and hasClickAction()).performClick()
        rule.waitForIdle()
        assertTrue(c.recordWalks == 1)
    }

    @Test fun positionOffersRecordingOnlyWithPreciseLocationAndNoWalkUnderway() {
        val located = LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(1), demands = setOf(LocationDemand.SKY))
        val c = rule.launchChrome(full.open(Route.Position), LiveUi(located, now = now))
        rule.onNodeWithTag("position-record").assertIsDisplayed()
        rule.onNodeWithTag("position-record").performClick()
        rule.waitForIdle()
        assertTrue(c.recordWalks == 1)
    }

    @Test fun positionHidesRecordingWithApproximateLocationOrAWalkUnderway() {
        val approx = LiveLocation(LocationAccess.APPROXIMATE, LocationSourceState.PERMISSION_REQUIRED, null)
        val walking = RecordingUi("w", "Walk", SessionState.PAUSED, null)
        val live = mutableStateOf(LiveUi(approx, now = now))
        rule.setContent {
            AlidadeTheme { BushlineLayout(full.open(Route.Position), ShellActions({}, {}, {}), live.value) { Box(Modifier) } }
        }
        assertTrue(rule.onAllNodes(hasTestTag("position-record")).fetchSemanticsNodes().isEmpty())
        rule.runOnUiThread { live.value = LiveUi(LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(1)), recording = walking, now = now) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodes(hasTestTag("position-record")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun walkKeepsItsGapsAsGaps() {
        val runs = listOf(listOf(RecordedPoint(LatLon(-40.96, 173.05), 1_000, 5.0)), listOf(RecordedPoint(LatLon(-40.961, 173.05), 61_000, 5.0)))
        rule.launchChrome(full.open(Route.Recording("w1")).copy(detent = Detent.Full),
            LiveUi(walks = listOf(RecordingSummary("w1", "Morning walk", 1_000, 61_000, runs, true))))
        // The title shows twice: in the header and in the Name field below it.
        rule.onAllNodesWithText("Morning walk")[0].assertIsDisplayed()
        rule.onNodeWithText("left as a gap", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNode(hasText("Share GPX") and hasClickAction()).assertIsDisplayed()
    }
}
