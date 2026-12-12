package nz.bushline.app.panels

import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.tracking.SavedLine
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.ListSort
import nz.bushline.app.shell.ListView
import nz.bushline.app.shell.YourKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.gpx.GpxReader
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.gpx.LeftOut
import nz.bushline.shared.gpx.ReceivedGpx
import nz.bushline.shared.plan.ImportedFrom
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ImportPageTest {
    private val gpx = """<gpx version="1.1" creator="t"><trk><name>Day</name>
        <trkseg><trkpt lat="-41.0" lon="173.0"><ele>10</ele><time>2026-01-03T18:45:00Z</time></trkpt><trkpt lat="-41.01" lon="173.0"><ele>90</ele><time>2026-01-03T22:31:00Z</time></trkpt></trkseg>
        <trkseg><trkpt lat="-41.02" lon="173.0"><ele>40</ele></trkpt><trkpt lat="-41.03" lon="173.0"><ele>20</ele></trkpt></trkseg></trk>
        <wpt lat="-41.0" lon="173.0"><name>Hut</name></wpt></gpx>"""
    private val draft = ImportDraft(listOf(ReceivedGpx("day.gpx", gpx.length.toLong(), GpxReader.read(gpx.encodeToByteArray()))))
    private val nz = ZoneId.of("Pacific/Auckland")

    @Test fun summaryAndFactsReadPlainly() {
        val c = draft.initial(LibraryFile())
        assertEquals("1 track · 1 place · 2.22 km", ImportText.summary(draft.summary(c)))
        assertEquals("Nothing chosen yet", ImportText.summary(draft.summary(c.copy(lines = emptySet(), places = emptySet()))))
        assertEquals("10–90 m, from the file", ImportText.heights(draft.summary(c).heights))
        assertEquals("Not in the file", ImportText.heights(null))
        val now = java.time.ZonedDateTime.of(2026, 6, 1, 0, 0, 0, 0, nz).toInstant().toEpochMilli()
        val s = draft.summary(c)
        assertEquals("Sun 4 Jan, 07:45–11:31 · 3 h 46 min", ImportText.recorded(s.start!!, s.end!!, nz, now))
        assertEquals("Sun 4 Jan 2026, 07:45–11:31 · 3 h 46 min", ImportText.recorded(s.start!!, s.end!!, nz, now + 365L * 86_400_000))
        assertEquals("2 points without usable coordinates; 1 segment with fewer than two points",
            ImportText.leftOut(LeftOut(badCoordinates = 2, shortSegments = 1)))
    }

    @Test fun savingOneRouteOpensItAndSavingSeveralThingsShowsYours() {
        val saved = draft.build(draft.initial(LibraryFile()), 1) { "id" }
        val importing = ShellState().open(Route.Library).open(Route.ImportGpx("s"))
        val many = importing.afterImport("s", saved)
        assertEquals(listOf(Route.Home, Route.Library, Route.Yours(YourKind.Routes)), many.stack)
        assertEquals(Detent.Half, many.detent)
        assertEquals(ListSort.Recent, many.list.sort)
        val fromElsewhere = ShellState(list = ListView("x", ListSort.Nearby)).open(Route.ImportGpx("s")).afterImport("s", saved)
        assertEquals(listOf(Route.Home, Route.Library, Route.Yours(YourKind.Routes)), fromElsewhere.stack)
        assertEquals(ListView(), fromElsewhere.list)
        val places = ImportDraft.Saved(emptyList(), listOf(SavedPlace("a", "A", Pt(-41.0, 173.0), "", 1), SavedPlace("b", "B", Pt(-41.0, 173.1), "", 1)))
        assertEquals(Route.Yours(YourKind.Places), importing.afterImport("s", places).route)
        val overAnotherList = ShellState().open(Route.Library).showYours(YourKind.Places).open(Route.ImportGpx("s")).afterImport("s", saved)
        assertEquals(listOf(Route.Home, Route.Library, Route.Yours(YourKind.Routes)), overAnotherList.stack)
        val one = importing.afterImport("s", saved.copy(places = emptyList()))
        assertEquals(listOf(Route.Home, Route.Library, Route.SavedRoute("id")), one.stack)
        val place = importing.afterImport("s", ImportDraft.Saved(emptyList(), listOf(SavedPlace("p", "Hut", Pt(-41.0, 173.0), "", 1))))
        assertEquals(Route.Place("p"), place.route)
        val planning = ShellState().startPlan(PlanDraft()).open(Route.ImportGpx("s")).afterImport("s", saved)
        assertEquals(Route.Plan, planning.route)
        val newer = importing.open(Route.ImportGpx("t")).afterImport("s", saved)
        assertEquals(listOf(Route.Home, Route.Library, Route.ImportGpx("t")), newer.stack)
    }

    @Test fun choosingAnotherFileReplacesTheFailedPreviewInsteadOfStacking() {
        val failed = ShellState().open(Route.Library).open(Route.ImportGpx("old"))
        assertEquals(listOf(Route.Home, Route.Library, Route.ImportGpx("new")), failed.showImport("new", "old").stack)
        assertEquals(listOf(Route.Home, Route.Library, Route.ImportGpx("new")), ShellState().open(Route.Library).showImport("new", null).stack)
    }

    @Test fun editingAnImportedRouteNeverReroutesItsLines() {
        val r = draft.build(draft.initial(LibraryFile()), 1) { "r" }.routes.single()
        val plan = PlanMath.editDraft(r)
        assertEquals(r.legs, PlanLegs().legs(plan))
        val toggled = plan.copy(follow = !plan.follow)
        assertEquals("the break between imported legs stays a gap", r.legs, PlanLegs().legs(toggled))
        val resaved = PlanMath.save(toggled, PlanLegs().legs(toggled), null, existing = r)
        assertEquals(r.imported, resaved.imported)
        assertEquals(plan.points.indices.toSet(), PlanMath.pinned(plan))
        val extended = plan.copy(points = plan.points + LatLon(-41.05, 173.0))
        assertEquals(plan.points.indices.toSet(), PlanMath.pinned(extended))
    }

    @Test fun followTakesOnePartNotTheGap() {
        val r = draft.build(draft.initial(LibraryFile()), 1) { "r" }.routes.single()
        val first = SavedLine.route(r, LatLon(-41.0, 173.0))!!.saved!!.whole!!
        val second = SavedLine.route(r, LatLon(-41.03, 173.0))!!.saved!!.whole!!
        assertEquals("part-1", first.partId)
        assertEquals("part-2", second.partId)
        assertEquals("the next piece is over a kilometre away", "part-1", SavedLine.route(r, LatLon(-41.01, 173.0))!!.saved!!.whole!!.partId)
        assertEquals("part-1", SavedLine.route(r, null)!!.saved!!.whole!!.partId)
        val loop = listOf(Pt(-41.0, 173.0), Pt(-41.01, 173.0), Pt(-41.01, 173.01), Pt(-41.0001, 173.0))
        val far = listOf(Pt(-42.0, 172.0), Pt(-42.01, 172.0))
        val looped = ImportDraft.route("l", "Loop", listOf(loop, far), ImportedFrom(importedMillis = 1), 1)
        assertEquals("at a loop's start, the loop is still to walk", "part-1", SavedLine.route(looped, LatLon(-41.0, 173.0))!!.saved!!.whole!!.partId)
        assertEquals(-41.02, second.vertices.first().latitude, 1e-9)
    }

    @Test fun previewKeepsLinesSeparateAndPlacesAsRings() {
        val json = previewGeoJson(draft, draft.initial(LibraryFile()))
        assertEquals(2, Regex("\"mode\":\"follow\"").findAll(json).count())
        assertEquals(0, Regex("\"mode\":\"straight\"").findAll(json).count())
        assertTrue("\"role\":\"via\"" in json)
        assertTrue("\"features\":[]" in previewGeoJson(draft, ImportDraft.Choice(emptySet(), emptySet(), name = "x")))
    }
}
