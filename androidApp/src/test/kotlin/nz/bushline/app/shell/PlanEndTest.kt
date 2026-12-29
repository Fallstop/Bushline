package nz.bushline.app.shell

import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which end the only point of a plan is, and what the next point, Undo and Redo make of it. */
class PlanEndTest {
    private val hut = LatLon(-43.72, 170.06)
    private val road = LatLon(-43.69, 170.09)
    private val pass = LatLon(-43.70, 170.07)
    private val from = PlanDraft().put(hut, "Mueller Hut")
    private val to = from.setArriving(true)

    @Test fun theTitleSaysWhichEndThePlaceIs() {
        assertTrue(from.hasOneEnd)
        assertEquals("From Mueller Hut", from.endTitle())
        assertEquals("To Mueller Hut", to.endTitle())
        assertEquals("From dropped pin", PlanDraft(begunFrom = listOf(Route.Pin(hut))).put(hut).endTitle())
        assertEquals("From point 1", PlanDraft().put(hut).endTitle())
        // Another point than the one the plan began with is no pin, whatever page is below.
        assertEquals("From point 1", PlanDraft(begunFrom = listOf(Route.Pin(hut))).put(road).endTitle())
        assertEquals("From point 1", PlanDraft(begunFrom = listOf(Route.Hut("mueller"))).put(hut).endTitle())
        assertEquals("To your position", PlanDraft().put(hut, YOUR_POSITION).setArriving(true).endTitle())
        assertEquals("From near Mueller Hut", PlanDraft().put(hut, "Near Mueller Hut").endTitle())
        assertEquals("From Hooker Valley Track", PlanDraft().put(hut, "On Hooker Valley Track").endTitle())
        assertEquals("From where I was, 3:40 pm", PlanDraft().put(hut, "Where I was, 3:40 pm").endTitle())
    }

    @Test fun onToTheNextPointGoesBeforeThePlace() {
        val plan = to.put(road, "White Horse Hill")
        assertEquals(listOf(road, hut), plan.points)
        assertEquals(mapOf(0 to "White Horse Hill", 1 to "Mueller Hut"), plan.pointNames)
        assertFalse(plan.arriving)
        assertFalse(plan.hasOneEnd)
        assertEquals(listOf(road, hut, pass), plan.put(pass).points)
        assertEquals(listOf(hut, road), from.put(road).points)
        assertEquals(to, to.put(hut, "Again"))
    }

    @Test fun undoAndRedoKeepTheEndAndTheOrder() {
        val plan = to.put(road, "White Horse Hill").put(pass)
        val one = plan.undoEdit().undoEdit()
        assertEquals("To Mueller Hut", one.endTitle())
        assertEquals(listOf(hut), one.points)
        val none = one.undoEdit()
        assertTrue(none.points.isEmpty())
        assertEquals("To Mueller Hut", none.redoEdit().endTitle())
        val again = none.redoEdit().redoEdit().redoEdit()
        assertEquals(plan.points, again.points)
        assertEquals(plan.pointNames, again.pointNames)
        assertEquals("From Mueller Hut", from.put(road).undoEdit().endTitle())
        // Turning the switch is a new choice, so what was undone at the other end does not come back.
        val turned = to.put(road).undoEdit().setArriving(false)
        assertEquals("From Mueller Hut", turned.redoEdit().endTitle())
        assertEquals(listOf(hut), turned.redoEdit().points)
        assertEquals(listOf(road, hut), to.put(road).undoEdit().setArriving(true).redoEdit().points)
        // Reversed first, then taken back one by one.
        assertEquals("To Mueller Hut", to.put(road).reverseRoute().undoEdit().undoEdit().endTitle())
    }

    @Test fun aNameBeingTypedStaysWithItsPoint() {
        val plan = to.copy(naming = 0).put(road)
        assertEquals(1, plan.naming)
        assertEquals(mapOf(1 to "Mueller Hut (DOC)"), plan.named("Mueller Hut (DOC)").pointNames)
        assertNull(plan.named(null).naming)
        assertEquals(0, plan.undoEdit().naming)
        assertEquals(0, from.copy(naming = 0).put(road).naming)
        assertEquals(0, plan.reverseRoute().naming)
        assertEquals(1, plan.put(pass).naming)
        // Its point is gone, and the name with it.
        val gone = plan.removePoint(1)
        assertNull(gone.naming)
        assertEquals(gone, gone.named("Mueller Hut"))
        assertEquals("To the hut", to.copy(naming = -1).put(road).named("To the hut").name)
    }

    @Test fun aPointLeftOnItsOwnStaysTheEndItWas() {
        val plan = from.put(road, "White Horse Hill")
        val start = plan.removePoint(1)
        val end = plan.removePoint(0)
        assertEquals("From Mueller Hut", start.endTitle())
        assertEquals("To White Horse Hill", end.endTitle())
        assertEquals(listOf(pass, road), end.put(pass).points)
        assertEquals(plan.points, end.undoEdit().points)
        assertEquals("From Mueller Hut", end.undoEdit().undoEdit().endTitle())
        assertEquals("To White Horse Hill", end.undoEdit().redoEdit().endTitle())
    }

    @Test fun aNewFirstPointIsAStartAndAnEditedOneKeepsItsEnd() {
        val emptied = to.removePoint(0)
        assertTrue(emptied.needsStart)
        val next = emptied.put(road, "White Horse Hill")
        assertEquals("From White Horse Hill", next.endTitle())
        assertEquals("To Mueller Hut", next.undoEdit().undoEdit().endTitle())
        val moved = to.copy(editing = PointEdit(0, PointEdit.Action.Move)).put(pass)
        assertEquals("To point 1", moved.endTitle())
        assertEquals("To Sealy Tarns", moved.renamePoint(0, "Sealy Tarns").endTitle())
        val after = to.copy(editing = PointEdit(0, PointEdit.Action.InsertAfter)).put(road)
        assertEquals(listOf(hut, road), after.points)
        assertEquals("To Mueller Hut", after.undoEdit().endTitle())
    }

    @Test fun onlyAPlanWithOnePointAndNothingBeingEditedHasTheSwitch() {
        val measure = PlanDraft(measuring = true, follow = false).put(hut)
        for (plan in listOf(PlanDraft(), measure, from.copy(editing = PointEdit(0)), from.put(road))) {
            assertFalse(plan.hasOneEnd)
            assertEquals(plan, plan.setArriving(true))
        }
        assertEquals(listOf(hut, road), measure.setArriving(true).put(road).points)
        assertTrue(PlanDraft().needsStart)
        assertTrue(to.needsStart)
        assertFalse(from.needsStart)
        assertFalse(to.copy(editing = PointEdit(0, PointEdit.Action.Move)).needsStart)
    }

    @Test fun thePositionIsNotOfferedAsTheOtherEndOfItself() {
        assertTrue(from.isAt(LatLon(hut.lat + 0.00001, hut.lon)))
        assertFalse(from.isAt(road))
        // At the hut, 55 m from where its point was moved onto the track.
        assertTrue(from.isAt(LatLon(hut.lat + 0.0005, hut.lon)))
        assertFalse(from.isAt(LatLon(hut.lat + 0.001, hut.lon)))
        // Moved onto the nearest track, and the walker has gone on since.
        assertTrue(PlanDraft().put(hut, YOUR_POSITION).isAt(pass))
    }

    @Test fun theOnlyPointIsNotItsOwnOtherEnd() {
        assertTrue(from.isOnly(hut, null))
        assertTrue(from.isOnly(LatLon(hut.lat + 0.0005, hut.lon), "Mueller Hut"))
        assertTrue(from.isOnly(LatLon(hut.lat + 0.0005, hut.lon), YOUR_POSITION))
        assertFalse(from.isOnly(road, YOUR_POSITION))
        assertFalse(from.isOnly(LatLon(hut.lat + 0.0005, hut.lon), "Old hut site"))
        assertFalse(from.isOnly(road, "Mueller Hut"))
        assertFalse(from.put(road).isOnly(hut, "Mueller Hut"))
    }

    @Test fun theSecondPointAsksForBothEndsToBeInSight() {
        val from = from.copy(begunFrom = listOf(Route.Hut("mueller")))
        val to = from.setArriving(true)
        assertNull(from.initialFit)
        val fit = to.put(road).initialFit!!
        assertEquals(listOf(road, hut), fit.unlessShown)
        assertEquals(listOf(hut.lat, road.lat, hut.lon, road.lon), listOf(fit.south, fit.north, fit.west, fit.east))
        assertNull(to.put(road).copy(initialFit = null).put(pass).initialFit)
        assertNull(from.copy(editing = PointEdit(0, PointEdit.Action.Move)).put(road).initialFit)
        assertNull(PlanDraft(measuring = true, follow = false).put(hut).put(road).initialFit)
    }

    @Test fun aPlanDrawnByHandLeavesTheMapStillUnlessItEndsAtThePosition() {
        assertNull(from.put(road).initialFit)
        assertFalse(from.showsBothEnds("Hooker Hut"))
        assertEquals(listOf(hut, road), from.put(road, YOUR_POSITION).initialFit!!.unlessShown)
    }
}
