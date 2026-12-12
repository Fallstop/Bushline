package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.panels.LocalScreenReader
import nz.bushline.app.shell.BushlineLayout
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveActions
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YourKind
import nz.bushline.app.shell.YoursActions
import nz.bushline.app.theme.AlidadeTheme
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.UserLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryChromeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val camera = CameraReadout(LatLon(-40.95, 173.05), 13.0, 0.0, 9.5)
    private val pts = listOf(LatLon(-40.956, 173.057), LatLon(-40.916, 173.048))
    private val route = SavedRoute("r1", "Anchorage to Bark Bay", pts.map(Pt::of), RoutePlanner.legs(pts, null), 10, 10)
    private val places = listOf(
        SavedPlace("p1", "Swim stop", Pt(-40.953, 173.064), createdMillis = 20),
        SavedPlace("p2", "Car park", Pt(-41.29, 174.78), createdMillis = 30),
    )
    private var library = LibraryFile()
    private var state: ShellState? = null
    private val deletedWalks = mutableListOf<String>()
    private val removedLayers = mutableListOf<String>()
    private val walks = listOf(RecordingSummary("w1", "Morning walk", 1_000, 61_000,
        listOf(listOf(RecordedPoint(LatLon(-40.95, 173.05), 1_000, 5.0), RecordedPoint(LatLon(-40.951, 173.05), 61_000, 5.0))), true))

    /** The chrome over a stand-in map, with a library that really changes when the pages ask it to. */
    private val lifecycle = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun launch(initial: ShellState, start: LibraryFile = LibraryFile(routes = listOf(route), places = places), reader: Boolean = false) {
        rule.runOnUiThread { lifecycle.registry.currentState = Lifecycle.State.RESUMED }
        library = start
        rule.setContent {
            var s by remember { mutableStateOf(initial) }
            var lib by remember { mutableStateOf(start) }
            state = s; library = lib
            val yours = YoursActions(
                savePlace = { p, done -> lib = lib.copy(places = lib.places.filterNot { it.id == p.id } + p); done(true) },
                deletePlace = { id -> lib = lib.copy(places = lib.places.filterNot { it.id == id }) },
                saveRoute = { r, _, done -> lib = lib.copy(routes = lib.routes.filterNot { it.id == r.id } + r); done(nz.bushline.app.library.RouteSave.SAVED) },
                deleteRoute = { id -> lib = lib.copy(routes = lib.routes.filterNot { it.id == id }) },
                deleteWalk = { id -> deletedWalks += id },
                putLayer = { l -> lib = lib.copy(layers = lib.layers.map { if (it.id == l.id) l else it }) },
                removeLayer = { id -> removedLayers += id; lib = lib.copy(layers = lib.layers.filterNot { it.id == id }) },
            )
            val actions = ShellActions({ s = it(s) }, {}, {}, LiveActions(yours = yours))
            AlidadeTheme {
                CompositionLocalProvider(LocalScreenReader provides reader, LocalLifecycleOwner provides lifecycle) {
                    BushlineLayout(s, actions, LiveUi(yours = lib, walks = walks.filterNot { it.id in deletedWalks }, doc = TEST_DOC)) { Box(Modifier.fillMaxSize().background(Color.LightGray)) }
                }
            }
        }
    }

    @Test fun largeLibraryScrollsWithoutComposingOffScreenItemsAndRestoresTheSelectedRow() {
        val list = LibraryFile(places = List(2_000) { i ->
            SavedPlace("p$i", "Camp $i", Pt(-41.0 + i / 100_000.0, 173.0), createdMillis = i.toLong(),
                note = if (i == 25) "Near the kānuka" else "")
        })
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places).copy(detent = Detent.Full), list)
        fun waitFor(id: Int) = rule.waitUntil(7_000) { rule.onAllNodesWithTag("item-p$id").fetchSemanticsNodes().isNotEmpty() }
        waitFor(1_999)
        rule.onNodeWithTag("item-p499").assertDoesNotExist()
        rule.onNodeWithTag("sheet").performScrollToIndex(1_501)
        rule.onNodeWithTag("item-p499").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(Route.Place("p499"), state!!.route)
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor(499)
        rule.onNodeWithTag("item-p499").assertIsDisplayed()
        rule.onNodeWithTag("sheet").performScrollToIndex(0)
        rule.onNodeWithTag("list-search").performTextInput("kanuka")
        waitFor(25)
        rule.onNodeWithTag("item-p25").assertIsDisplayed()
        rule.onNodeWithTag("item-p1999").assertDoesNotExist()
    }

    @Test fun editPlaceSavesNameAndNotesTogetherAndMakesNotesSearchable() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places)
            .open(Route.Place("p1"), Detent.Full))
        rule.onNodeWithText("Edit name and notes").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Name").performScrollTo().performTextReplacement("Tent")
        rule.onNodeWithContentDescription("Place notes").performScrollTo().performTextInput("Below the kōwhai tree")
        rule.onNodeWithText("Save changes").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(Route.Place("p1"), state!!.route)
        assertEquals("Tent", library.places.single { it.id == "p1" }.name)
        assertEquals("Below the kōwhai tree", library.places.single { it.id == "p1" }.note)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithTag("list-search").performTextInput("kowhai")
        rule.onNodeWithTag("item-p1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("item-p2").assertDoesNotExist()
    }

    @Test fun exportGroupsCanBeChosenAndNoSelectionCannotCreateAnEmptyFile() {
        launch(ShellState(camera = camera).open(Route.Library).copy(detent = Detent.Full))
        rule.onNodeWithText("Export GPX files").performScrollTo().performClick()
        rule.onNodeWithText("Save ZIP").performScrollTo().assertIsEnabled()
        for (label in listOf("Routes · 1", "Walks · 1", "Places · 2")) {
            rule.onNodeWithText(label).performScrollTo().performClick()
        }
        rule.onNodeWithText("Save ZIP").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Places · 2").performScrollTo().performClick()
        rule.onNodeWithText("Includes private notes").assertExists()
        rule.onNodeWithText("Save ZIP").performScrollTo().assertIsEnabled()
        rule.assertTouchTargets()
    }

    @Test fun libraryHoldsYourThingsFirstAndUtilitiesBelow() {
        launch(ShellState(camera = camera).open(Route.Library).copy(detent = Detent.Full))
        rule.onNodeWithTag("library-import").assertIsDisplayed().assertHasClickAction()
        rule.onNodeWithTag("shelf-routes").assertIsDisplayed()
        rule.onNodeWithTag("shelf-places").assertIsDisplayed()
        rule.onNodeWithTag("shelf-layers").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("About Bushline").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Your position").performScrollTo().assertIsDisplayed()
        rule.assertTouchTargets()
        rule.onNodeWithTag("shelf-places").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(Route.Yours(YourKind.Places), state!!.route)
    }

    @Test fun placesCanBeSearchedSortedRenamedAndDeletedWithUndo() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places).copy(detent = Detent.Full))
        rule.onNode(hasText("Nearby") and hasClickAction()).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("list-search").performTextInput("swim")
        rule.onNodeWithText("Car park").assertDoesNotExist()
        rule.onNodeWithContentDescription("More for Swim stop").performClick()
        rule.onNodeWithText("Rename").performClick()
        rule.onNodeWithContentDescription("New name for Swim stop").performTextReplacement("Te Pukatea swim")
        rule.onNodeWithContentDescription("Save name").performClick()
        rule.waitForIdle()
        assertEquals("Te Pukatea swim", library.places.first { it.id == "p1" }.name)
        rule.onNodeWithContentDescription("More for Te Pukatea swim").performClick()
        rule.onNodeWithText("Delete").performClick()
        // The row becomes its own undo; nothing is removed until that has passed.
        rule.onNodeWithText("Deleted “Te Pukatea swim”").assertIsDisplayed()
        assertTrue(library.places.any { it.id == "p1" })
        rule.onNodeWithText("Undo").performClick()
        rule.onNodeWithText("Te Pukatea swim").assertIsDisplayed()
        rule.assertTouchTargets()
        rule.onNodeWithContentDescription("More for Te Pukatea swim").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.mainClock.advanceTimeBy(10_000)
        rule.waitForIdle()
        assertTrue(library.places.none { it.id == "p1" })
    }

    @Test fun aDeletedWalkKeepsItsJournalUntilTheUndoHasPassed() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Walks).copy(detent = Detent.Full))
        rule.onNodeWithContentDescription("More for Morning walk").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Undo").performClick()
        rule.mainClock.advanceTimeBy(10_000)
        rule.waitForIdle()
        assertTrue(deletedWalks.isEmpty())
        rule.onNodeWithContentDescription("More for Morning walk").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        assertTrue(deletedWalks.isEmpty())
        rule.mainClock.advanceTimeBy(10_000)
        rule.waitForIdle()
        assertEquals(listOf("w1"), deletedWalks)
        rule.onNodeWithText("Record your first walk").assertIsDisplayed()
    }

    @Test fun aDeletedLayerIsSwitchedOffAtOnceAndOnlyRemovedOnceTheUndoHasPassed() {
        val layer = UserLayer("l1", "Club map", UserLayer.Kind.TILES, url = "https://tiles.example.invalid/{z}/{x}/{y}.png")
        launch(ShellState(camera = camera).open(Route.Library).open(Route.YourLayers).copy(detent = Detent.Full), LibraryFile(layers = listOf(layer)))
        rule.onNodeWithContentDescription("More for Club map").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        assertEquals(false, library.layers.single().visible)
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals(true, library.layers.single().visible)
        rule.onNodeWithContentDescription("More for Club map").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.mainClock.advanceTimeBy(10_000)
        rule.waitForIdle()
        assertEquals(listOf("l1"), removedLayers)
        assertTrue(library.layers.isEmpty())
    }

    @Test fun leavingTheListOrSearchingPastTheRowStillFinishesTheDelete() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places).copy(detent = Detent.Full))
        rule.onNodeWithContentDescription("More for Car park").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithTag("list-search").performTextInput("swim")
        rule.onNodeWithText("Undo").assertDoesNotExist()
        rule.mainClock.advanceTimeBy(10_000)
        rule.waitForIdle()
        assertTrue(library.places.none { it.id == "p2" })
        rule.onNodeWithContentDescription("More for Swim stop").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        assertTrue(library.places.isEmpty())
    }

    @Test fun withAScreenReaderTheUndoWaitsForTheUserNotATimer() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places).copy(detent = Detent.Full), reader = true)
        rule.onNodeWithContentDescription("More for Car park").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.mainClock.advanceTimeBy(60_000)
        rule.waitForIdle()
        rule.onNodeWithText("Undo").assertIsDisplayed()
        assertTrue(library.places.any { it.id == "p2" })
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        assertTrue(library.places.none { it.id == "p2" })
    }

    @Test fun aPendingDeleteFinishesWhenTheAppStops() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places).copy(detent = Detent.Full), reader = true)
        rule.onNodeWithContentDescription("More for Car park").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        assertTrue(library.places.any { it.id == "p2" })
        rule.runOnUiThread { lifecycle.registry.currentState = Lifecycle.State.CREATED }
        rule.waitForIdle()
        assertTrue(library.places.none { it.id == "p2" })
    }

    @Test fun anEmptyListTeachesHowToMakeTheFirstOne() {
        launch(ShellState(camera = camera).open(Route.Library).showYours(YourKind.Places).copy(detent = Detent.Full), LibraryFile())
        rule.onNodeWithText("Keep a place").assertIsDisplayed()
        rule.onNodeWithText("Long-press anywhere on the map", substring = true).assertIsDisplayed()
    }

    @Test fun homeShowsAShortListThatLeadsToTheLibrary() {
        launch(ShellState(camera = camera, detent = Detent.Full))
        rule.onNodeWithText("Swim stop").assertIsDisplayed()
        // Everything fits in the short list, so there is no "All N in Library" below it; the start leads there.
        rule.onNodeWithTag("all-yours").assertDoesNotExist()
        rule.onNodeWithTag("library").performClick()
        rule.waitForIdle()
        assertEquals(Route.Library, state!!.route)
    }
}
