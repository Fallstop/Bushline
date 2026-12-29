package nz.bushline.app.shell

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LibraryCodec
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import org.junit.Assert.*
import org.junit.Test

class PlanEditsTest {
    private val a = LatLon(-41.0, 173.1)
    private val b = LatLon(-41.0, 173.2)
    private val c = LatLon(-41.0, 173.3)
    private val d = LatLon(-41.0, 173.4)
    private val base = PlanDraft().put(a, "Tūī").put(c, "Lookout")

    @Test fun insertionMovementAndRemovalAreReversibleWithoutCopyingLegs() {
        val added = base.copy(editing = PointEdit(0, PointEdit.Action.InsertAfter)).put(b, "Bridge")
        assertEquals(listOf(a, b, c), added.points)
        assertEquals(mapOf(0 to "Tūī", 1 to "Bridge", 2 to "Lookout"), added.pointNames)
        val moved = added.copy(editing = PointEdit(1, PointEdit.Action.Move)).put(d)
        assertEquals(listOf(a, d, c), moved.points)
        assertEquals(mapOf(0 to "Tūī", 2 to "Lookout"), moved.pointNames)
        val removed = moved.removePoint(1)
        assertEquals(base.pointNames, removed.pointNames)
        assertEquals(moved.points, removed.undoEdit().points)
        assertEquals(added.pointNames, removed.undoEdit().undoEdit().pointNames)
        assertEquals(base.points, removed.undoEdit().undoEdit().undoEdit().points)
        assertEquals(removed, removed.undoEdit().undoEdit().redoEdit().redoEdit())
        assertTrue(removed.undoEdit().put(b).redo.isEmpty())
    }

    @Test fun loopsAreExplicitAndAReverseKeepsNames() {
        assertEquals(base, base.put(c, "Duplicate"))
        val rev = base.reverseRoute()
        assertEquals("Lookout", rev.pointNames[0])
        assertEquals(base.pointNames, rev.undoEdit().pointNames)
        val loop = rev.closeLoop()
        assertEquals(listOf(c, a, c), loop.points)
        assertEquals("Lookout", loop.pointNames[2])
        assertEquals(loop, loop.closeLoop())
        assertEquals(64, (1..100).fold(base) { draft, i -> draft.put(if (i % 2 == 0) b else d) }.undo.size)
    }

    @Test fun editsCannotReplaceImportedGeometryOrJoinGaps() {
        fun leg(x: LatLon, y: LatLon, mode: LegMode) = Leg(mode, listOf(Pt.of(x), Pt.of(y)))
        val kept = mapOf(
            a to b to leg(a, b, LegMode.IMPORTED), b to c to leg(b, c, LegMode.STRAIGHT),
            c to d to leg(c, d, LegMode.IMPORTED),
        )
        val points = listOf(a, b, c, d)
        val plan = PlanDraft(points = points, kept = OriginalLegs(points, kept.values.toList()), keptFollow = false)
        assertEquals(plan, plan.reverseRoute())
        for (i in plan.points.indices) {
            assertEquals(plan, plan.removePoint(i))
            assertEquals(plan.points, plan.copy(editing = PointEdit(i, PointEdit.Action.Move)).put(a).points)
            if (i < 3) assertFalse(plan.canInsertAfter(i))
            assertEquals(plan, plan.setLegMode(i, false))
        }
        val engine = PlanLegs()
        assertEquals(kept.values.toList(), engine.legs(plan))
        assertFalse(engine.builtGraph)
        assertTrue(engine.known(plan).ready)
    }

    @Test fun aRouteRemembersTheDrawingModeAndOnlyNamedWaypointsTakeSpace() {
        val engine = PlanLegs()
        assertFalse(engine.known(base).ready)
        val legs = engine.legs(base)
        assertTrue(engine.known(base).ready)
        assertFalse(engine.builtGraph)
        val saved = PlanMath.save(base, legs, null)
        assertEquals("Tūī to Lookout", saved.name)
        val file = LibraryCodec.encode(LibraryFile(routes = listOf(saved)))
        val edit = PlanMath.editDraft(LibraryCodec.decode(file).routes.single())
        assertEquals(base.pointNames, edit.pointNames)
        assertTrue(edit.follow)
        assertEquals(legs, PlanLegs().legs(edit))
        val empty = PlanMath.save(base.copy(pointNames = emptyMap(), follow = false), legs, null)
        assertFalse("pointNames" in LibraryCodec.encode(LibraryFile(routes = listOf(empty))))
    }

    @Test fun exceptionsMoveWithTheirLegsWhenSplittingReversingAndUndoing() {
        val mixed = PlanDraft(points = listOf(a, c, d)).setLegMode(0, false)
        assertFalse(mixed.follows(0))
        assertTrue(mixed.follows(1))
        assertTrue(mixed.follow)
        val inserting = mixed.copy(editing = PointEdit(0, PointEdit.Action.InsertAfter))
        assertFalse(inserting.snapForEdit())
        assertTrue(mixed.copy(editing = PointEdit(1, PointEdit.Action.Move)).snapForEdit())
        val split = inserting.put(b)
        assertEquals(mapOf(0 to false, 1 to false), split.legModes)
        assertFalse(split.copy(editing = PointEdit(1, PointEdit.Action.Move)).snapForEdit())
        assertEquals(mixed.legModes, split.undoEdit().legModes)
        assertEquals(split.legModes, split.undoEdit().redoEdit().legModes)
        val reverse = split.reverseRoute()
        assertEquals(mapOf(2 to false, 1 to false), reverse.legModes)
        assertEquals(split.legModes, reverse.undoEdit().legModes)
        for (i in split.points.indices) {
            val removed = split.removePoint(i)
            assertTrue(removed.legModes.keys.all { it in 0 until removed.points.lastIndex })
            assertTrue(sameDraft(split, removed.undoEdit()))
            assertTrue(sameDraft(removed, removed.undoEdit().redoEdit()))
        }
        val named = mixed.renamePoint(1, " Saddle ").renamePlan("Traverse")
        assertEquals("Saddle", named.pointNames[1])
        assertEquals("Traverse", named.name)
        assertTrue(sameDraft(mixed, named.undoEdit().undoEdit()))
        assertTrue(named.renamePoint(1, null).pointNames.isEmpty())
        assertTrue(mixed.setLegMode(0, null).follows(0))
        assertTrue(mixed.setFollow(false).setLegMode(1, true).follows(1))
    }

    @Test fun anOffTrackLegDoesNotAffectTheOtherLegOrLoseItsSavedGeometry() {
        val pts = listOf(a, b, c)
        val bend = LatLon(-41.001, 173.15)
        val bog = LatLon(-41.001, 173.25)
        val graph = nz.bushline.shared.plan.LineGraph(listOf(
            nz.bushline.shared.plan.Snappable("L", "Track", listOf(a, bend, b, bog, c))))
        val engine = PlanLegs(graph = graph)
        val mixed = PlanDraft(points = pts).setLegMode(1, false)
        val legs = engine.legs(mixed)
        assertEquals(listOf(LegMode.FOLLOWS_LINE, LegMode.STRAIGHT), legs.map { it.mode })
        assertTrue(legs.first().points.any { it.latLon == bend })
        assertEquals(listOf(Pt.of(b), Pt.of(c)), legs.last().points)
        val saved = PlanMath.save(mixed, legs, null)
        val edit = PlanMath.editDraft(LibraryCodec.decode(LibraryCodec.encode(LibraryFile(routes = listOf(saved)))).routes.single())
        assertTrue(edit.follow)
        assertEquals(mixed.legModes, edit.legModes)
        assertEquals(legs, PlanLegs().legs(edit))
        val restored = engine.legs(edit.setLegMode(1, null))
        assertTrue(restored.all { it.mode == LegMode.FOLLOWS_LINE })
        assertEquals(legs.first(), restored.first())
        assertTrue(restored.last().points.any { it.latLon == bog })
        assertEquals(listOf(LegMode.STRAIGHT, LegMode.FOLLOWS_LINE), PlanLegs().legs(edit.reverseRoute()).map { it.mode })
    }

    @Test fun backCancelsTheCurrentEditBeforeClosingAPlan() {
        val state = ShellState().startPlan(base.copy(editing = PointEdit(0))).open(Route.FindPoint)
        assertEquals(Route.Plan, state.backOrConfirm().route)
        val resumed = state.backOrConfirm().backOrConfirm()
        assertEquals(base, resumed.plan)
        assertEquals(Confirm.DiscardPlan, resumed.backOrConfirm().confirm)
    }

    @Test fun closingASavedRouteAsksOnlyOnceSomethingHasChanged() {
        val pts = listOf(a, b, c)
        val saved = PlanMath.save(PlanDraft(name = "Ridge", points = pts, follow = false), PlanLegs().legs(PlanDraft(points = pts, follow = false)), null)
        val page = ShellState().open(Route.SavedRoute(saved.id))
        val open = page.startPlan(PlanMath.editDraft(saved))
        val draft = open.plan!!
        assertEquals(page, open.backOrConfirm())
        // Choosing a point changes nothing. The first Back only lets go of it.
        assertEquals(page, open.copy(plan = draft.copy(editing = PointEdit(1))).backOrConfirm().backOrConfirm())
        val changes = mapOf(
            "point" to draft.put(d), "removed" to draft.removePoint(1), "reversed" to draft.reverseRoute(), "name" to draft.renamePlan("Spur"),
            "point name" to draft.renamePoint(1, "Saddle"), "following" to draft.setFollow(true), "leg" to draft.setLegMode(0, true),
            "being named" to draft.copy(naming = -1),
        )
        for ((what, plan) in changes) {
            val asked = open.copy(plan = plan).backOrConfirm()
            assertEquals(what, Confirm.DiscardPlan, asked.confirm)
            assertEquals(what, Route.Plan, asked.route)
        }
    }
}
