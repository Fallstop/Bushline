package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.pack.CatalogueState
import nz.bushline.app.pack.LibraryState
import nz.bushline.app.pack.PackState
import nz.bushline.app.shell.BushlineLayout
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.Tab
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
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.*
import org.junit.Assert.assertTrue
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
    private val section = SectionChoice.definition(TEST_PACK.tracks.single(), "r", SectionDraft("doc:M", partIndex = 0))

    private fun launch(initial: ShellState, live: LiveUi) {
        rule.setContent {
            var state by remember { mutableStateOf(initial) }
            AlidadeTheme {
                BushlineLayout(state, PackState.Ready(TEST_PACK), ShellActions({ state = it(state) }, {}, {}), live) {
                    Box(Modifier.fillMaxSize().background(Color.LightGray))
                }
            }
        }
    }

    private fun recording(status: ProjectionStatus?, fixAge: Long, state: SessionState = SessionState.ACTIVE) = RecordingUi(
        "s", "Two Part Track (part 1)", state, section, status,
        ProgressCandidate(300.0, 300.0, section.endMetres - 300, 3.0, 0, 0.3, -40.96, 173.054, null), fix(fixAge),
        fixCount = 4,
    )

    private fun assertTargets() {
        val minPx = with(rule.density) { 47.5f * density }
        val small = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.size.width < minPx || it.size.height < minPx }
            .map { (it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)).toString() + " " + it.size }
        assertTrue("Small targets: $small", small.isEmpty())
    }

    @Test fun followStripSaysStaleInsteadOfOnSectionAndKeepsHeightsHonest() {
        val live = LiveUi(LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(45), demands = setOf(LocationDemand.RECORDING)),
            recording = recording(ProjectionStatus.MATCHED, fixAge = 45), now = now)
        launch(ShellState(camera = camera), live)
        rule.onNodeWithText("NO RECENT FIX").assertIsDisplayed()
        rule.onNodeWithText("last matched · 300 m of", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause recording").assertIsDisplayed()
        rule.onNodeWithTag("crosshair").assertDoesNotExist()
        rule.onNodeWithTag("grab").performClick()
        rule.onNodeWithText("Unknown: this track has no verified elevation data").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("above the WGS84 ellipsoid, not sea level", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("088° true, from GNSS movement").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Part 1 of 2, not joined").performScrollTo().assertIsDisplayed()
        assertTargets()
        rule.onNode(hasText("End") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("End this recording?", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun pausedAndOffRouteStatesNeverClaimProgressIsCurrent() {
        launch(ShellState(camera = camera), LiveUi(recording = recording(ProjectionStatus.OFF_ROUTE, 2), now = now))
        rule.onNodeWithText("OFF ROUTE").assertIsDisplayed()
        rule.onNodeWithContentDescription("Off route. last matched", substring = true).assertIsDisplayed()
        rule.onNodeWithText("last matched ·", substring = true).assertIsDisplayed()
    }

    @Test fun packsSayDownloadsAreUnavailableWithoutAServer() {
        val live = LiveUi(library = LibraryState(bundled = PackState.Ready(TEST_PACK), catalogue = CatalogueState.NotConfigured))
        launch(ShellState(camera = camera).selectTab(Tab.Packs).copy(detent = Detent.Full), live)
        rule.onNodeWithText("Downloading more packs isn't available yet", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Included with the app", substring = true).performScrollTo().assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("Check for packs").fetchSemanticsNodes().isEmpty())
        assertTargets()
    }

    @Test fun skyShowsReportedSatellitesOnlyWhenAskedAndMarksStaleness() {
        val sats = listOf(
            SatelliteSnapshot(5, "GPS", true, 45.0, 60.0, 38.0, null),
            SatelliteSnapshot(12, "GALILEO", true, 200.0, 20.0, 30.0, 1.57542e9),
            SatelliteSnapshot(7, "GLONASS", false, null, null, null, null),
        )
        val live = LiveUi(LiveLocation(LocationAccess.PRECISE, LocationSourceState.REQUESTING, fix(1), gnss = GnssSnapshot(now, sats),
            diagnosticsAvailable = true, demands = setOf(LocationDemand.SKY)), now = now)
        launch(ShellState(camera = camera).selectTab(Tab.Sky).copy(skyLive = true), live)
        rule.onNodeWithText("2 used · 3 reported").assertIsDisplayed()
        rule.onNodeWithContentDescription("Sky plot: 2 satellites with positions, 2 used in the fix").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("No position or signal reported").performScrollTo().assertIsDisplayed()
        assertTargets()
    }

    @Test fun headingTapeKeepsMapRotationAndMagneticCompassApart() {
        val reading = OrientationSnapshot(now, 68.4, 0.0, 0.0, HeadingAccuracy.MEDIUM, 12.0, ScreenRotation.ROTATION_0)
        launch(ShellState(camera = camera.copy(bearing = 30.0), compass = true), LiveUi(compass = LiveCompass(OrientationState.LISTENING, reading), now = now))
        rule.onNode(isToggleable() and hasClickAction()).assert(androidx.compose.ui.test.SemanticsMatcher("map then compass") { n ->
            val d = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
            d.startsWith("Map rotated 030°") && d.contains("Compass 068° magnetic, accuracy medium, within about 12°")
        })
        rule.onNodeWithText("068°M").assertIsDisplayed()
    }

    @Test fun sectionPickerOffersSeparatePartsDirectionsAndAStartAction() {
        launch(ShellState(camera = camera).selectTrack("doc:M").copy(draft = SectionDraft("doc:M"), detent = Detent.Full), LiveUi(now = now))
        rule.onNodeWithText("Follow a section".uppercase()).assertIsDisplayed()
        rule.onNode(hasText("Start following") and hasClickAction()).assertIsDisplayed()
        rule.onNodeWithText("they are not joined", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNode(hasText("Part 2", substring = true) and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("Part 2 of 2", substring = true).assertIsDisplayed()
        rule.onNode(hasText("Start at the north end") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("Clipped at the pack edge", substring = true).performScrollTo().assertIsDisplayed()
        assertTargets()
    }
}
