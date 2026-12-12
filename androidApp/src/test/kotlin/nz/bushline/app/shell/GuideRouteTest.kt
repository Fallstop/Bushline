package nz.bushline.app.shell

import java.nio.file.Files
import nz.bushline.app.library.RouteFiles
import nz.bushline.app.map.UserOverlays
import nz.bushline.app.tracking.SavedLine
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.RoutePlanner
import org.junit.Assert.*
import org.junit.Test

class GuideRouteTest {
    private val line = List(640) { LatLon(-41.0 + it * .00001, 173.0) }
    private val fork = listOf(line.last(), LatLon(-41.0, 173.1))
    private val circuit = listOf(LatLon(-41.25, 173.0), LatLon(-41.24, 173.02), LatLon(-41.25, 173.0))
    private val ref = GuideRef("doc-walk:example", "walk", "Loop and spur", line.first(), null, null, 0, 0)
    private val parts = listOf(line, fork, circuit)

    @Test fun archiveEditAndExportKeepSeparatePiecesEvenWhereTheyTouch() {
        val route = PlanMath.guideRoute(ref, parts, 10)
        assertEquals(parts, route.parts)
        assertEquals(parts.sumOf(Polyline::length), route.length, 1e-6)
        assertEquals(2, route.legs.indices.count { RoutePlanner.isGap(route.legs, it) })
        assertNull(route.imported)
        val temp = Files.createTempDirectory("guide-route").toFile()
        try {
            val disk = RouteFiles(temp)
            disk.write(LibraryFile(routes = listOf(route)))
            val entry = disk.read().routes.single()
            assertEquals(ref.id, entry.guideId)
            assertNotNull(entry.archive)
            val full = disk.open(entry)
            val draft = PlanMath.editDraft(full)
            assertTrue(draft.follow)
            val kept = draft.points.zipWithNext().mapIndexed { i, (a, b) ->
                draft.kept!!.get(i, a, b, follow = false, originalFollow = true)!!
            }
            val edit = PlanMath.save(draft, kept, null, 12, full)
            assertEquals(ref.id, edit.guideId)
            assertEquals(parts, edit.parts)
            assertFalse("\"mode\":\"straight\"" in UserOverlays.RouteGeometry().draw(edit.legs, draft.points))
            assertEquals(3, "<trkseg>".toRegex().findAll(Exchange.routeGpx(edit)).count())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun directFollowSelectsANearbyPieceWithoutChangingTheLibrary() {
        val closest = SavedLine.guide(ref.id, "release", ref.name, parts, circuit[1])!!
        assertEquals(2, closest.partIndex)
        val selected = closest.saved!!
        assertEquals(ref.id, selected.whole!!.routeId)
        assertEquals("release", selected.whole.revision)
        assertEquals(parts, selected.source.pieces.map { it.points })
        assertEquals(1, SavedLine.guide(ref.id, "release", ref.name, parts, line.last())!!.partIndex)
        assertEquals(1, SavedLine.guide(ref.id, "release", ref.name, parts, fork.last())!!.partIndex)
        assertNull(SavedLine.guide(ref.id, "release", ref.name, listOf(emptyList()), null))
    }
    @Test fun linksHaveABackPathAndOnlyTheActiveLineIsSelected() {
        val walk = ShellState().open(Route.DocWalk(ref.id))
        val hut = walk.open(Route.Hut("clinton"), linked = true)
        assertNull(hut.selectedWalkId)
        assertEquals(walk, hut.back())
        assertEquals(walk, hut.open(Route.DocWalk(ref.id), linked = true))
        assertEquals(Route.Home, walk.selectHut("clinton").back().route)
        val draft = SavedLine.guide(ref.id, "release", ref.name, parts, null)!!
        val follow = walk.follow(ref.id, draft)
        assertNull(follow.selectedWalkId)
        assertEquals(ref.id, follow.back().selectedWalkId)
    }
}
