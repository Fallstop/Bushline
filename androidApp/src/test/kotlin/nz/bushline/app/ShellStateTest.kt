package nz.bushline.app

import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.ListSort
import nz.bushline.app.shell.ListView
import nz.bushline.app.shell.YourKind
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.grabLabel
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellStateTest {
    @Test fun incomingLocationAndGpxKeepTheirPageAndLeaveTheDraftReadyToUse() {
        val p = LatLon(-41.0, 173.0)
        val draft = PlanDraft(points = listOf(p, LatLon(-41.1, 173.01)), legModes = mapOf(0 to false))
        for (link in listOf(Route.Lookup("Kōwhai"), Route.Pin(p), Route.ImportGpx("inbox"))) {
            val s = ShellState().open(link).recoverPlan(draft, recording = false)
            assertEquals(link, s.route)
            assertEquals(Route.Plan, s.back().route)
            assertSame(draft, s.checkpoint)
            assertSame(draft, s.back().plan)
            assertSame(draft, s.startPlan(PlanDraft()).plan)
        }
        assertEquals(Route.Plan, ShellState().recoverPlan(draft, recording = false).route)
    }

    @Test fun aRecordingOrEarlyMeasurementKeepsTheEarlierCheckpoint() {
        val draft = PlanDraft(points = listOf(LatLon(-40.9, 173.4), LatLon(-41.2, 173.5)))
        val s = ShellState().startPlan(draft)
        val recording = s.recordingHome()
        assertEquals(Route.Home, recording.route)
        assertEquals(draft, recording.checkpoint)
        assertEquals(draft, recording.resumeInterrupted().plan)
        val restarted = ShellState().recoverPlan(draft, recording = true)
        assertEquals(recording, restarted)
        val early = ShellState().startPlan(PlanDraft(measuring = true)).recoverPlan(draft, recording = false)
        assertEquals(draft, early.checkpoint)
        assertEquals(draft, early.back().plan)
        val other = draft.copy(name = "New hike", session = PlanDraft.nextSession())
        val race = ShellState().startPlan(other).recoverPlan(draft, recording = false)
        assertEquals(draft, race.checkpoint)
        assertEquals(other, race.copy(interrupted = null).checkpoint)
        assertEquals(draft, race.resumeInterrupted().plan)
    }

    @Test fun aWalkTurnedFromAWatchLeavesTheScreenAsItsOwnButtonsDo() {
        val asked = ShellState(confirm = Confirm.EndRecording)
        assertNull(asked.recordingTurned(SessionState.ACTIVE, SessionState.STOPPED).confirm)
        assertNull(asked.recordingTurned(SessionState.PAUSED, null).confirm)
        assertSame(asked, asked.recordingTurned(SessionState.ACTIVE, SessionState.PAUSED))
        assertEquals(Confirm.DiscardPlan, ShellState(confirm = Confirm.DiscardPlan).recordingTurned(SessionState.ACTIVE, SessionState.STOPPED).confirm)

        assertTrue(ShellState().recordingTurned(SessionState.PAUSED, SessionState.ACTIVE).keepCentred)
        assertFalse(ShellState().recordingTurned(null, SessionState.ACTIVE).keepCentred)
        assertFalse(ShellState().startPlan(PlanDraft()).recordingTurned(SessionState.PAUSED, SessionState.ACTIVE).keepCentred)
    }

    @Test fun opensOnTheMapAtPeek() {
        val s = ShellState()
        assertEquals(listOf(Route.Home), s.stack)
        assertEquals(Detent.Peek, s.detent)
        assertEquals("Show details", grabLabel(Detent.Peek, Detent.Half))
        assertEquals("Expand panel fully", grabLabel(Detent.Half, Detent.Full))
        assertEquals("Collapse panel", grabLabel(Detent.Half, Detent.Peek))
    }

    @Test fun placesReplaceEachOtherInsteadOfPilingUp() {
        val s = ShellState().selectHut("doc:H").selectTrack("doc:T").open(Route.Pin(LatLon(-41.0, 173.0)))
        assertEquals(listOf(Route.Home, Route.Pin(LatLon(-41.0, 173.0))), s.stack)
        assertEquals(Detent.Peek, s.detent)
        assertEquals(listOf(Route.Home), s.back().stack)
    }

    @Test fun toolsStackAndBackReturnsThroughThem() {
        val s = ShellState().open(Route.Library).open(Route.Offline)
        assertEquals(listOf(Route.Home, Route.Library, Route.Offline), s.stack)
        assertEquals(Detent.Half, s.detent)
        assertEquals(Route.Library, s.back().route)
        assertEquals(listOf(Route.Home, Route.Library), s.open(Route.Library).stack)
    }

    @Test fun libraryListsKeepTheirOrderButStartWithAFreshSearch() {
        val s = ShellState(list = ListView("bay", ListSort.Nearby)).open(Route.Library).showYours(YourKind.Places)
        assertEquals(listOf(Route.Home, Route.Library, Route.Yours(YourKind.Places)), s.stack)
        assertEquals(ListView("", ListSort.Nearby), s.list)
        assertEquals(Detent.Half, s.detent)
        val opened = s.open(Route.Place("p"))
        assertEquals(Route.Yours(YourKind.Places), opened.back().route)
        assertEquals(Detent.Peek, opened.detent)
    }

    @Test fun aboutIsOnePageReachedFromTheLibrary() {
        val s = ShellState().open(Route.Library).open(Route.About)
        assertEquals(listOf(Route.Home, Route.Library, Route.About), s.stack)
        assertEquals(Route.Library, s.back().route)
    }

    @Test fun selectionSurvivesAToolOpenedOverIt() {
        val s = ShellState().selectTrack("doc:T").open(Route.Layers)
        assertEquals("doc:T", s.selectedTrackId)
        assertNull(s.back().back().selectedTrackId)
    }

    @Test fun followCarriesItsDraftAndBackDropsIt() {
        val s = ShellState().selectTrack("doc:T").follow("doc:T")
        assertEquals(Route.Follow("doc:T"), s.route)
        assertEquals("doc:T", s.draft?.trackId)
        assertNull(s.back().draft)
        assertNull(s.home().draft)
    }

    @Test fun backAtHomeCollapsesThenStops() {
        val s = ShellState(detent = Detent.Full, query = "anch")
        val collapsed = s.back()
        assertEquals(Detent.Peek, collapsed.detent)
        assertEquals("", collapsed.query)
        assertSame(collapsed, collapsed.back())
    }

    @Test fun planningReplacesTheOpenPlaceAndClosingThePlanReturnsToIt() {
        val open = ShellState().open(Route.Library).showYours(YourKind.Places).open(Route.Place("p"))
        val s = open.startPlan(PlanDraft(points = listOf(LatLon(-41.0, 173.0))))
        assertEquals(open.stack.dropLast(1) + Route.Plan, s.stack)
        assertTrue(s.planning)
        assertNull(s.selectedPlaceId)
        val back = s.backOrConfirm()
        assertNull(back.plan)
        assertEquals(open.stack, back.stack)
        assertEquals(Detent.Peek, back.detent)
        assertEquals(Route.Yours(YourKind.Places), back.back().route)
        assertEquals(listOf(Route.Home), ShellState().startPlan(PlanDraft()).backOrConfirm().stack)
    }

    @Test fun discardingAPlanReturnsToItsPlaceAndThePagesUnderIt() {
        val hut = Route.Hut("doc:H")
        val open = ShellState().open(Route.DocWalk("doc-walk:W")).open(hut, linked = true)
        val drawn = open.startPlan(PlanDraft(points = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.01))))
        val asked = drawn.backOrConfirm()
        assertEquals(Confirm.DiscardPlan, asked.confirm)
        assertEquals(open.stack, asked.copy(confirm = null).back().stack)
        // The same hut read over the plan, from its stops, does not take the way back with it.
        val read = drawn.open(Route.PlanProfile).open(hut, linked = true)
        assertEquals(hut, read.route)
        assertEquals(open.stack, read.back().back().back().stack)
        // An earlier draft waits under the place, not over it.
        val earlier = PlanDraft(name = "Earlier", points = drawn.plan!!.points)
        val both = drawn.copy(interrupted = earlier).back()
        assertEquals(hut, both.route)
        assertEquals(earlier, both.plan)
    }

    @Test fun measuringIsAPlanThatSaysSo() {
        val s = ShellState().open(Route.Library).startPlan(PlanDraft(measuring = true))
        assertEquals(listOf(Route.Home, Route.Library, Route.Plan), s.stack)
        assertTrue(s.plan!!.measuring)
    }

    @Test fun headingUpIsTheOnlyCompassChoice() {
        val s = ShellState()
        assertEquals(false, s.headingUp)
        assertEquals(true, s.toggleHeadingUp().headingUp)
        assertEquals(false, s.toggleHeadingUp().toggleHeadingUp().headingUp)
    }

    @Test fun savedThingsAreThingsAndToolsAreNot() {
        assertTrue(Route.SavedRoute("r").isThing && Route.Place("p").isThing && Route.Recording("w").isThing)
        assertTrue(!Route.Layers.isThing && !Route.Plan.isThing)
        val s = ShellState().open(Route.Place("p")).open(Route.SavedRoute("r"))
        assertEquals(listOf(Route.Home, Route.SavedRoute("r")), s.stack)
    }

    @Test fun aFollowDraftSurvivesAToolOpenedOverIt() {
        val s = ShellState().selectTrack("doc:T").follow("doc:T").copy(draft = nz.bushline.app.tracking.SectionDraft("doc:T", startMetres = 40.0))
        val back = s.toggle(Route.Layers).toggle(Route.Layers)
        assertEquals(Route.Follow("doc:T"), back.route)
        assertEquals(40.0, back.draft!!.startMetres, 0.0)
    }

    @Test fun backAsksBeforeDroppingAPlanWorthKeeping() {
        val s = ShellState().startPlan(PlanDraft(points = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.01))))
        val asked = s.backOrConfirm()
        assertEquals(nz.bushline.app.shell.Confirm.DiscardPlan, asked.confirm)
        assertEquals(Route.Plan, asked.route)
        assertNull(asked.backOrConfirm().confirm)
        assertEquals(Route.Home, ShellState().startPlan(PlanDraft(measuring = true, points = s.plan!!.points)).backOrConfirm().route)
    }

    @Test fun toolButtonsToggleTheirPageAndAnythingOpenedFromIt() {
        val open = ShellState().selectHut("doc:H").toggle(Route.Layers)
        assertEquals(Route.Layers, open.route)
        assertEquals(listOf(Route.Home, Route.Hut("doc:H")), open.toggle(Route.Layers).stack)
        assertEquals(listOf(Route.Home, Route.Hut("doc:H")), open.open(Route.AddLayer).toggle(Route.Layers).stack)
    }

    @Test fun editingKeepsSavedLegsUntilTheirPointsMove() {
        val a = LatLon(-41.0, 173.0); val b = LatLon(-41.0, 173.01); val c = LatLon(-41.01, 173.01)
        val curvy = nz.bushline.shared.plan.Leg(nz.bushline.shared.plan.LegMode.FOLLOWS_LINE,
            listOf(a, LatLon(-40.995, 173.005), b).map(nz.bushline.shared.plan.Pt::of), listOf("doc:T#0"))
        val straight = nz.bushline.shared.plan.RoutePlanner.leg(b, c, null)
        val r = nz.bushline.shared.plan.SavedRoute("r", "R", listOf(a, b, c).map(nz.bushline.shared.plan.Pt::of), listOf(curvy, straight), 1, 1)
        val draft = nz.bushline.app.shell.PlanMath.editDraft(r)
        // No tracks loaded at all: the saved following leg is still drawn as saved.
        assertEquals(listOf(curvy, straight), nz.bushline.app.shell.PlanLegs().legs(draft))
        val moved = draft.copy(points = listOf(a, b, LatLon(-41.02, 173.01)))
        assertEquals(curvy, nz.bushline.app.shell.PlanLegs().legs(moved).first())
        assertEquals(nz.bushline.shared.plan.LegMode.STRAIGHT, nz.bushline.app.shell.PlanLegs().legs(draft.copy(follow = false)).first().mode)
    }

    @Test fun eachDrawingSessionKeepsItsOwnIdentityThroughEdits() {
        val a = PlanDraft()
        val b = PlanDraft()
        assertTrue(a.session != b.session)
        assertEquals(a.session, a.copy(points = listOf(LatLon(-41.0, 173.0))).session)
    }

    @Test fun measuringFromFollowKeepsTheChosenSection() {
        val s = ShellState().selectTrack("doc:T").follow("doc:T").copy(draft = nz.bushline.app.tracking.SectionDraft("doc:T", startMetres = 40.0))
        val back = s.startPlan(PlanDraft(measuring = true)).back()
        assertEquals(Route.Follow("doc:T"), back.route)
        assertEquals(40.0, back.draft!!.startMetres, 0.0)
    }

    @Test fun aToolButtonNeverClosesAPlanDrawnOverIt() {
        val plan = PlanDraft(points = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.01)))
        val s = ShellState().open(Route.Layers).selectTrack("doc:T").startPlan(plan)
        assertEquals(listOf(Route.Home, Route.Layers, Route.Plan), s.stack)
        val forward = s.toggle(Route.Layers)
        assertEquals(listOf(Route.Home, Route.Plan, Route.Layers), forward.stack)
        assertEquals(plan.points, forward.plan!!.points)
        assertEquals(Route.Plan, forward.toggle(Route.Layers).route)
        assertSame(s.plan, forward.toggle(Route.Layers).plan)
    }
}
