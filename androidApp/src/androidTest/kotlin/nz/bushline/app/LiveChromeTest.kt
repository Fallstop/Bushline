package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapBridge
import nz.bushline.app.panels.AreaFrame
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import kotlinx.coroutines.flow.update
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.offline.AreaDraft
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.GuideAlert
import nz.bushline.shared.doc.GuideAlerts
import nz.bushline.shared.tileapi.Point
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
import nz.bushline.app.shell.GeoLink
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

    @Test fun nextControlOnlyAppearsWithARecentUnambiguousMatch() {
        val path = section.copy(points = listOf(SectionPoint(section.vertices.lastIndex, section.endMetres, "Saddle")))
        val matched = recording(ProjectionStatus.MATCHED, 1).copy(section = path)
        val live = mutableStateOf(LiveUi(recording = matched, now = now))
        rule.setContent {
            AlidadeTheme { BushlineLayout(full, ShellActions({}, {}, {}), live.value) { Box(Modifier) } }
        }
        rule.onNodeWithText("Next · Saddle").assertIsDisplayed()
        rule.onNodeWithTag("follow-next").performClick()
        rule.assertTouchTargets()
        for (other in listOf(matched.copy(status = ProjectionStatus.AMBIGUOUS), matched.copy(status = ProjectionStatus.OFF_ROUTE),
            matched.copy(lastFix = fix(45)), matched.copy(state = SessionState.PAUSED))) {
            rule.runOnUiThread { live.value = live.value.copy(recording = other) }
            rule.onNodeWithTag("follow-next").assertDoesNotExist()
        }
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

    /** A quote's notes make the sheet taller; the area must not alternate between the two heights. */
    @Test fun aSheetThatGrowsAndShrinksSettlesOnOneArea() {
        val drafts = (rule.activity.application as BushlineApplication).graph.offline.draft
        val previous = drafts.value
        val project = MapBridge.fromScreen
        try {
            MapBridge.fromScreen = { p -> LatLon(-36.8 - p.y / 10_000, 174.0 + p.x / 10_000) }
            drafts.value = AreaDraft(layers = setOf("osm"))
            val sheet = mutableStateOf(240.dp)
            rule.setContent { AlidadeTheme { AreaFrame(64.dp, sheet.value, camera, follow = true, page = Route.NewArea) } }
            fun ringAt(height: Dp) = rule.runOnIdle { sheet.value = height }.let { rule.runOnIdle { drafts.value?.ring } }
            val first = ringAt(240.dp)
            val grown = ringAt(262.dp)
            assertTrue("the frame clears a taller sheet", first != null && grown != null && grown != first)
            assertTrue(ringAt(240.dp) == grown)
            assertTrue(ringAt(262.dp) == grown)
        } finally { MapBridge.fromScreen = project; drafts.value = previous }
    }

    @Test fun aHandDrawnAreaCannotBeAcceptedUntilItsEdgesAreValid() {
        val drafts = (rule.activity.application as BushlineApplication).graph.offline.draft
        val previous = drafts.value
        try {
            drafts.value = AreaDraft(layers = setOf("osm"), name = "Custom area")
            rule.launchChrome(ShellState(camera = camera).open(Route.Offline).open(Route.NewArea))
            rule.onNodeWithTag("draw-area").performClick()
            rule.onNodeWithText("Use area").assertIsNotEnabled()
            val a = Point(173.0, -41.0)
            val b = Point(173.1, -41.0)
            val c = Point(173.1, -41.1)
            val d = Point(173.0, -41.1)
            rule.runOnIdle { drafts.update { r -> r?.edit { it.add(a).add(b).add(d).add(c) } } }
            rule.onNodeWithText("Edges cross", substring = true).assertIsDisplayed()
            rule.onNodeWithText("Use area").assertIsNotEnabled()
            val undo = rule.onNodeWithContentDescription("Undo corner change")
            val left = undo.fetchSemanticsNode().boundsInRoot.left
            undo.performClick()
            rule.onNodeWithText("Use area").assertIsEnabled()
            assertTrue(undo.fetchSemanticsNode().boundsInRoot.left == left)
            rule.onNodeWithContentDescription("Redo corner change").performClick()
            rule.onNodeWithText("Use area").assertIsNotEnabled()
            undo.performClick()
            rule.onNodeWithText("Use area").performClick()
            rule.onNodeWithText("Edit").assertIsDisplayed()
            assertTrue(drafts.value?.ring == listOf(a, b, d))
            assertTrue(drafts.value?.name == "Custom area" && drafts.value?.layers == setOf("osm"))
            rule.onNodeWithTag("draw-area").performClick()
            rule.onNodeWithText("Use rectangle").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Area to download", substring = true).assertIsDisplayed()
            assertTrue(drafts.value?.drawing == null)
        } finally { drafts.value = previous }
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

    @Test fun nextHutSpeaksItsOwnAlertCountAndLinksBackToThePreview() {
        val hut = DocHut("doc:H1", "H1", "Coast Hut", LatLon(-40.96, 173.055), "hut", emptyMap())
        val doc = TEST_DOC.copy(huts = listOf(hut))
        val alerts = listOf("First notice", "Second notice").map { GuideAlert(null, it, emptyList()) }
        val guide = DocGuide(emptyMap(), emptyList(), mapOf(hut.id to GuideAlerts(null, alerts)), "test", null, "")
        val c = rule.launchChrome(ShellState(camera = camera).follow("doc:M"), LiveUi(now = now, doc = doc, guide = guide))
        rule.waitUntil(6000) { rule.onAllNodesWithText("Coast Hut").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("2 DOC alerts").assertIsDisplayed()
        rule.onNodeWithTag("follow-next").performClick()
        rule.waitForIdle()
        assertTrue(c.state!!.route == Route.Hut(hut.id))
        rule.onNodeWithText("First notice", substring = true).assertIsDisplayed()
        assertTrue(c.state!!.back().route == Route.Follow("doc:M"))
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

    @Test fun openANamedDocTrackFromItsLinkAndKeepAPlanUnderneath() {
        val link = GeoLink.Doc("doc:M", LatLon(-43.0, 175.0))
        val started = ShellState(camera = camera).startPlan(nz.bushline.app.shell.PlanDraft())
        val captured = rule.launchChrome(started.open(Route.SharedDoc(link)), LiveUi(now = now))
        rule.waitUntil(5_000) { captured.state?.route == Route.Track("doc:M") }
        assertTrue(captured.state!!.back().route == Route.Plan)
        assertTrue(captured.state!!.stack.none { it is Route.SharedDoc })
    }

    @Test fun savedRouteCanBeFollowedEditedAndShared() {
        val pts = listOf(LatLon(-40.96, 173.05), LatLon(-40.96, 173.06))
        val r = SavedRoute("r1", "Ridge loop", pts.map(Pt::of), RoutePlanner.legs(pts, null), 1, 1,
            pointNames = mapOf(0 to "Camp", 1 to "South ridge"))
        val captured = rule.launchChrome(full.open(Route.SavedRoute("r1")).copy(detent = Detent.Full), LiveUi(yours = LibraryFile(routes = listOf(r))))
        rule.onNodeWithText("Ridge loop").assertIsDisplayed()
        rule.onNode(hasText("Follow") and hasClickAction()).assertIsDisplayed()
        rule.onNode(hasText("Edit") and hasClickAction()).assertIsDisplayed()
        rule.onNodeWithContentDescription("Share Ridge loop as GPX").assertIsDisplayed()
        rule.onNodeWithText("with no track", substring = true).assertIsDisplayed()
        rule.onNode(hasText("Follow") and hasClickAction()).performClick()
        rule.waitUntil(5_000) { captured.state?.draft?.saved != null }
        assertTrue(captured.starts.isEmpty())
        rule.onNodeWithText("with no track", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Records your walk", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Next · South ridge").assertIsDisplayed()
        rule.onNodeWithText("Other way").performClick()
        rule.onNodeWithText("Next · Camp").assertIsDisplayed()
        rule.onNodeWithText("Reverse", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("start-walk").performClick()
        val selected = captured.starts.single()
        assertTrue(selected.routeId == "route:r1")
        assertTrue(selected.direction == nz.bushline.shared.tracking.TravelDirection.REVERSE)
        assertTrue(SectionChoice.startPoint(selected) == pts.last())
    }

    @Test fun followingAnEarlierWalkOffersEachRunAndStartsOnlyTheChosenOne() {
        val runs = listOf(-40.96, -40.99).mapIndexed { index, lat ->
            listOf(RecordedPoint(LatLon(lat, 173.05), 1_000L + index * 100_000L, 5.0),
                RecordedPoint(LatLon(lat, 173.06), 61_000L + index * 100_000L, 5.0))
        }
        val captured = rule.launchChrome(full.open(Route.Recording("w1")).copy(detent = Detent.Full),
            LiveUi(walks = listOf(RecordingSummary("w1", "Morning walk", 1_000, 161_000, runs, true))))
        rule.onNodeWithText("Follow").performClick()
        rule.waitUntil(5_000) { captured.state?.draft?.saved != null }
        rule.onNodeWithText("Piece 2").performScrollTo().performClick()
        rule.waitUntil(5_000) { captured.state?.draft?.partIndex == 1 }
        rule.onNodeWithTag("start-walk").performScrollTo().performClick()
        val selected = captured.starts.single()
        assertTrue(selected.routeId == "walk:w1")
        assertTrue(selected.partId == "part-2")
        assertTrue(selected.vertices.map { it.point } == runs[1].map { it.at })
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
        rule.onNodeWithText("a gap in this walk. The distance skips it.", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNode(hasText("Share GPX") and hasClickAction()).assertIsDisplayed()
    }

    @Test fun aFinishedRecordingLinksStraightToTheRightLibraryWalk() {
        val run = listOf(RecordedPoint(LatLon(-40.96, 173.05), 1_000, 5.0),
            RecordedPoint(LatLon(-40.9601, 173.05), 11_000, 5.0))
        val walk = RecordingSummary("w2", "First steps", 1_000, 11_000, listOf(run), true)
        val ended = RecordingUi(walk.id, walk.title, SessionState.STOPPED, null, fixCount = 2, walkedMetres = walk.distance)
        val captured = rule.launchChrome(full, LiveUi(walks = listOf(walk), recording = ended))
        rule.onNodeWithText("10 s · Saved to Walks", substring = true).assertIsDisplayed()
        rule.onNodeWithText("View walk").performClick()
        rule.waitForIdle()
        assertTrue(captured.state?.route == Route.Recording(walk.id))
        rule.onNodeWithText("Share GPX").assertIsDisplayed()
    }
}
