package nz.bushline.app.shell

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.plan.ImportedFrom
import nz.bushline.shared.plan.Pt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DraftStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "draft")
    private val a = LatLon(-41.0, 173.0)
    private val b = LatLon(-41.1, 173.1)
    private val c = LatLon(-41.5, 173.5)
    private val plan = PlanDraft(follow = false).put(a, "Whare").put(b, "Tūī Basin")

    @Test fun reopensNamesModeAndPointsWithoutSelectionHistoryOrTransientMeasurements() {
        val store = DraftStore(file)
        store.save(plan.copy(editing = PointEdit(1)))
        val restored = DraftStore(file).load(emptyList())!!
        assertTrue(sameDraft(plan, restored))
        assertTrue(restored.undo.isEmpty())
        assertNull(restored.editing)
        assertNotEquals(restored.session, plan.session)
        store.save(plan.copy(measuring = true))
        assertNull(store.load(emptyList()))
        store.save(plan)
        store.save(null)
        assertFalse(file.exists())
    }

    @Test fun repeatingAnImportedLoopRetainsBothTracksAndCheckpointsOnlyWaypoints() {
        val start = Pt.of(a)
        val first = listOf(start, Pt.of(b), start)
        val second = listOf(start, Pt.of(c), start)
        val saved = ImportDraft.route("id", "Loop", listOf(first, second), ImportedFrom("test.gpx", null, 1), 1)
        val edited = PlanMath.editDraft(saved).put(b, "New end")
        val store = DraftStore(file)
        store.save(edited)
        assertTrue(file.length() < 256)
        val restored = store.load(listOf(saved))!!
        val legs = PlanLegs().legs(restored)
        assertEquals(first, legs[0].points)
        assertEquals(second, legs[1].points)
        assertEquals(3, legs.size)
        assertEquals(setOf(0, 1, 2), PlanMath.pinned(restored))
        assertNull(store.load(emptyList()))
        assertNull(store.load(listOf(saved.copy(updatedMillis = 2))))
    }

    @Test fun aRecoveredEditOfASavedRouteStillKnowsWhetherItWasChanged() {
        val saved = PlanMath.save(plan, PlanLegs().legs(plan), null, now = 1)
        val store = DraftStore(file)
        store.save(PlanMath.editDraft(saved))
        assertFalse(store.load(listOf(saved))!!.hasChanges)
        store.save(PlanMath.editDraft(saved).put(c))
        assertTrue(store.load(listOf(saved))!!.hasChanges)
        store.save(plan)
        assertTrue(store.load(emptyList())!!.hasChanges)
    }

    @Test fun explicitModesAndNamesSurviveCheckpointAndUndo() {
        val store = DraftStore(file)
        val mixed = plan.put(c).setLegMode(1, true).renamePlan("Traverse").renamePoint(1, "Pass")
        store.save(mixed)
        val loaded = store.load(emptyList())!!
        assertTrue(sameDraft(mixed, loaded))
        assertTrue(loaded.follows(1))
        assertFalse(loaded.follows(0))
        assertFalse(sameDraft(mixed, mixed.setLegMode(1, null)))
        assertEquals(emptyList<PlanChange>(), loaded.undo)
    }

    @Test fun startingFromALoopKeepsItsActualShapeThroughReverseAndRecovery() {
        val d = LatLon(-41.05, 173.20)
        val loop = listOf(a, b, d, c, a)
        val track = nz.bushline.shared.doc.DocTrack("doc:L", "L", "The Circuit", listOf(listOf(a, b), loop),
            mapOf("USER_STATUS" to listOf("CLSD"), "WEB_CATEGORY_TRACK" to listOf("Route")), null, false)
        val plan = PlanMath.trackDraft(track)!!
        val routing = PlanLegs()
        val legs = routing.legs(plan)
        assertEquals(3, plan.points.size)
        assertEquals(loop, nz.bushline.shared.plan.RoutePlanner.line(legs))
        assertTrue(legs.all { it.lineIds == listOf("doc:L#1") && it.runs.single().closed && it.runs.single().doc == 3 })
        val reverse = plan.reverseRoute()
        assertEquals(loop.reversed(), nz.bushline.shared.plan.RoutePlanner.line(routing.legs(reverse)))
        assertEquals(legs, routing.legs(reverse.undoEdit()))
        val store = DraftStore(file)
        store.save(reverse)
        val reopened = store.load(emptyList())!!
        assertEquals(track.id, reopened.sourceTrack)
        assertTrue(reopened.reversed)
        assertTrue(sameDraft(reverse, reopened))
        val seeded = reopened.copy(kept = PlanMath.trackDraft(track)!!.kept)
        assertEquals(loop.reversed(), nz.bushline.shared.plan.RoutePlanner.line(routing.legs(seeded)))
        assertFalse(routing.builtGraph)
        val saved = PlanMath.save(seeded, routing.legs(seeded), null)
        assertEquals(track.name, saved.name)
        assertEquals(legs, routing.legs(PlanMath.editDraft(saved).reverseRoute()))
    }

    @Test fun reversingALegReindexesItsRunsWithoutReroutingThem() {
        val vertices = listOf(a, b, c, LatLon(-41.6, 173.5))
        val leg = nz.bushline.shared.plan.Leg(nz.bushline.shared.plan.LegMode.FOLLOWS_LINE, vertices.map(Pt::of),
            listOf("road", "path"), listOf(nz.bushline.shared.plan.LegRun(0, 6, 30.0, "road"),
                nz.bushline.shared.plan.LegRun(1, 0, 90.0, "path")))
        val points = listOf(vertices.first(), vertices.last())
        val plan = PlanDraft(points = points, kept = OriginalLegs(points, listOf(leg)))
        val reversed = PlanLegs().legs(plan.reverseRoute()).single()
        assertEquals(leg.points.reversed(), reversed.points)
        assertEquals(listOf("path", "road"), reversed.lineIds)
        assertEquals(listOf(0, 2), reversed.runs.map { it.start })
        assertEquals(listOf("path", "road"), reversed.runs.map { it.name })
    }

    @Test fun openingAToolFromInsideAPlanDoesNotLoseEdits() {
        val state = ShellState().open(Route.Library).open(Route.Offline).startPlan(plan)
        val tools = state.open(Route.Layers).open(Route.Offline)
        assertTrue(tools.planning)
        assertEquals(plan, tools.back().back().plan)
        assertEquals(Route.Plan, tools.back().back().route)
    }

    @Test fun theEndThatTheOnlyPointIsComesBackWithIt() {
        val store = DraftStore(file)
        val one = PlanDraft().put(a, "Whare")
        assertFalse(sameDraft(one, one.setArriving(true)))
        store.save(one.setArriving(true))
        val restored = store.load(emptyList())!!
        assertEquals("To Whare", restored.endTitle())
        assertEquals(listOf(b, a), restored.put(b).points)
        store.save(one)
        assertEquals("From Whare", store.load(emptyList())!!.endTitle())
    }

    @Test fun draftsWrittenByEarlierVersionsStillOpen() {
        for (version in 1..3) {
            java.io.DataOutputStream(java.util.zip.GZIPOutputStream(file.outputStream())).use { out ->
                out.writeInt(version)
                out.writeUTF("")
                out.writeLong(-1)
                if (version >= 2) { out.writeUTF("doc:T"); out.writeBoolean(true) }
                out.writeUTF("Traverse")
                out.writeBoolean(false)
                if (version >= 3) { out.writeInt(1); out.writeInt(0); out.writeBoolean(true) }
                out.writeInt(2)
                for ((p, name) in listOf(a to "Whare", b to "")) {
                    out.writeDouble(p.lat); out.writeDouble(p.lon); out.writeDouble(Double.NaN); out.writeUTF(name)
                }
            }
            val old = DraftStore(file).load(emptyList())!!
            assertEquals(listOf(a, b), old.points)
            assertEquals(mapOf(0 to "Whare"), old.pointNames)
            assertEquals("Traverse", old.name)
            assertFalse(old.follow)
            assertEquals(version >= 2, old.reversed)
            assertEquals(if (version >= 3) mapOf(0 to true) else emptyMap<Int, Boolean>(), old.legModes)
            assertFalse(old.arriving)
        }
    }

    @Test fun truncatedCheckpointIsRejected() {
        val store = DraftStore(file)
        store.save(plan)
        file.writeBytes(file.readBytes().dropLast(4).toByteArray())
        assertThrows(IOException::class.java) { store.load(emptyList()) }
    }
}
