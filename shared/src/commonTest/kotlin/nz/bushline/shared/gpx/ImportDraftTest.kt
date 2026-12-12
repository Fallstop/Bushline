package nz.bushline.shared.gpx

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegRun
import nz.bushline.shared.plan.RunKind
import nz.bushline.shared.plan.strokes
import nz.bushline.shared.plan.LibraryCodec
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ImportDraftTest {
    private var n = 0
    private val id = { "id${++n}" }
    private fun draft(vararg files: Pair<String, String>) =
        ImportDraft(files.map { (name, s) -> ReceivedGpx(name, s.length.toLong(), GpxReader.read(s.encodeToByteArray())) })
    private fun import(gpx: String, name: String = "x.gpx"): SavedRoute {
        val d = draft(name to gpx)
        return d.build(d.initial(LibraryFile()), 1000L, id).routes.single()
    }

    @Test fun aTrackBecomesAnImportedRouteWithItsSegmentsBridgedByADashedLeg() {
        val r = import(GpxSamples.GARMIN, "Routeburn.gpx")
        assertEquals("Routeburn day 1", r.name)
        assertEquals(listOf(LegMode.IMPORTED, LegMode.STRAIGHT, LegMode.IMPORTED), r.legs.map { it.mode })
        assertEquals(r.legs.size + 1, r.waypoints.size)
        assertEquals(6, r.line.size)
        assertTrue(r.line.all { it.ele != null }, "heights survive, bridge included")
        assertEquals("Routeburn.gpx", r.imported?.file)
        assertEquals("eTrex 32x", r.imported?.creator)
        val walked = r.legs.filter { it.mode == LegMode.IMPORTED }.sumOf { it.length }
        assertEquals(walked, r.length, 1e-6, "the gap between segments isn't counted")
        r.legs.zipWithNext().forEach { (a, b) -> assertEquals(a.points.last(), b.points.first()) }
    }

    @Test fun waypointsBecomePlacesAndExportedRoutePointsAreNotOfferedByDefault() {
        val d = draft("huts.gpx" to GpxSamples.WAYPOINTS_ONLY)
        val saved = d.build(d.initial(LibraryFile()), 5L, id)
        assertTrue(saved.routes.isEmpty())
        assertEquals(listOf("Perry Saddle Hut", "Gouland Downs Hut – \"historic\"", "Waypoint 3"), saved.places.map { it.name })
        assertEquals(1050.0, saved.places[0].at.ele)
        assertEquals("<p>28 bunks &amp; a gas cooker</p>", saved.places[0].note)

        val exported = Exchange.routeGpx(import(GpxSamples.STRAVA))
        val again = draft("t.gpx" to exported)
        assertTrue(again.places.all { it.routePoint })
        assertTrue(again.initial(LibraryFile()).places.isEmpty())
    }

    @Test fun savedPlaceWithNotesSurvivesGpx() {
        val d = draft("huts.gpx" to GpxSamples.WAYPOINTS_ONLY)
        val hut = d.build(d.initial(LibraryFile()), 5L, id).places.first().let { p ->
            p.copy(note = "Track on the left & up.\nTe Tūī <camp>", at = p.at.copy(t = 1_790_000_000_012L))
        }
        val copy = draft("hut.gpx" to Exchange.placeGpx(hut))
        val found = copy.build(copy.initial(LibraryFile()), 5L, id).places.single()
        assertEquals(hut.name, found.name)
        assertEquals(hut.at, found.at)
        assertEquals(hut.note, found.note)
        assertFalse(Exchange.placeText(hut.name, hut.at.latLon).contains(hut.note))
    }

    @Test fun severalLinesSaveSeparatelyOrJoinedInFileOrder() {
        val d = draft("a.gpx" to GpxSamples.STRAVA, "b.gpx" to GpxSamples.ROUTE_ONLY)
        val c = d.initial(LibraryFile())
        assertEquals(setOf(0, 1), c.lines)
        assertFalse(d.savesOneRoute(c))
        assertEquals(listOf("Tongariro Alpine Crossing", "Marahau to Anchorage"), d.build(c, 1, id).routes.map { it.name })
        val joined = d.build(c.copy(join = true, name = "Summer", named = true), 1, id).routes.single()
        assertEquals("Summer", joined.name)
        assertEquals(listOf(LegMode.IMPORTED, LegMode.STRAIGHT, LegMode.IMPORTED), joined.legs.map { it.mode })
        assertEquals("a.gpx, b.gpx", joined.imported?.file)
        val s = d.summary(c)
        assertEquals(1, s.tracks); assertEquals(1, s.routes)
        assertEquals(1121.4, s.heights?.min); assertEquals(5, s.heights?.known); assertEquals(9, s.heights?.of)
        assertEquals(GpxTime.parse("2026-01-03T18:45:12Z"), s.start)
    }

    @Test fun anUnreadableFileSitsBesideTheReadableOnes() {
        val d = draft("ok.gpx" to GpxSamples.STRAVA, "bad.gpx" to GpxSamples.BILLION_LAUGHS)
        assertEquals(1, d.lines.size)
        assertEquals(GpxProblem.Dtd, d.failed.single().second)
    }

    @Test fun namesFallBackToTheFileThenToAPlainLabel() {
        assertEquals("trip", draft("trip.GPX" to GpxSamples.PREFIXED.replace("<g:name>Prefixed</g:name>", "")).suggestedName)
        val messy = draft("watch.gpx" to GpxSamples.MESSY)
        assertEquals(listOf("Day 1", "watch 2"), messy.lines.map { it.name })
        assertEquals("watch", messy.suggestedName)
    }

    @Test fun reimportingTheSameFileOffersNothingAlreadySaved() {
        val d = draft("g.gpx" to GpxSamples.GARMIN)
        val saved = d.build(d.initial(LibraryFile()), 1, id)
        val lib = LibraryFile(routes = saved.routes, places = saved.places)
        val again = draft("g.gpx" to GpxSamples.GARMIN).initial(lib)
        assertTrue(again.lines.isEmpty() && again.places.isEmpty())
    }

    @Test fun theNameFollowsTheOneKeptLineUntilItIsTyped() {
        val d = draft("watch.gpx" to GpxSamples.MESSY)
        val all = d.initial(LibraryFile())
        assertEquals("watch", d.name(all))
        assertEquals("watch 2", d.name(all.copy(lines = setOf(1))))
        assertEquals("Mine", d.name(all.copy(lines = setOf(1), name = "Mine", named = true)))
        assertEquals("watch 2", d.name(all.copy(lines = setOf(1), name = "  ", named = true)))
        assertEquals("watch 2", d.build(all.copy(lines = setOf(1)), 1, id).routes.single().name)
    }

    @Test fun subSecondTimesSurviveExport() {
        val gpx = GpxSamples.STRAVA.replace("2026-01-03T18:45:12Z</time>\n   </trkpt>", "2026-01-03T18:45:12.250Z</time>\n   </trkpt>")
        val r = import(gpx)
        assertEquals(GpxTime.parse("2026-01-03T18:45:12.250Z"), r.legs.first().points.first().t)
        assertTrue("<time>2026-01-03T18:45:12.250Z</time>" in Exchange.routeGpx(r))
        assertEquals(Exchange.routeGpx(r), Exchange.routeGpx(import(Exchange.routeGpx(r))))
    }

    @Test fun importedLegsSurviveTheLibraryFileWithHeightsAndTimes() {
        val r = import(GpxSamples.STRAVA)
        val back = LibraryCodec.decode(LibraryCodec.encode(LibraryFile(routes = listOf(r)))).routes.single()
        assertEquals(r, back)
        val plain = LibraryCodec.encode(LibraryFile(routes = listOf(r.copy(legs = r.legs.map { l -> l.copy(points = l.points.map { Pt(it.lat, it.lon) }) }, imported = null))))
        assertFalse("\"ele\"" in plain || "\"t\"" in plain || "imported" in plain, "absent fields stay out of the file")
    }

    @Test fun exportThenImportThenExportIsStable() {
        for (sample in listOf(GpxSamples.GARMIN, GpxSamples.STRAVA, GpxSamples.ROUTE_ONLY, GpxSamples.MESSY)) {
            val d = draft("s.gpx" to sample)
            val routes = d.build(d.initial(LibraryFile()).copy(join = true), 1, id).routes
            val first = Exchange.routeGpx(routes.single())
            val second = Exchange.routeGpx(import(first))
            assertEquals(first, second)
        }
    }

    @Test fun anImportedRouteExportsItsOwnPointsSegmentsHeightsAndTimes() {
        val r = import(GpxSamples.GARMIN)
        val back = assertIsRead(Exchange.routeGpx(r)).lines.single()
        val original = assertIsRead(GpxSamples.GARMIN).lines.single()
        assertEquals(original.segments, back.segments)
    }

    @Test fun aPlannedRouteKeepsItsGeometryThroughExportAndImport() {
        val pts = listOf(LatLon(-41.0, 172.99), LatLon(-41.005, 173.0), LatLon(-40.995, 173.004))
        val planned = SavedRoute("p", "Planned", pts.map(Pt::of), RoutePlanner.legs(pts, null, follow = false), 1, 1)
        val imported = import(Exchange.routeGpx(planned))
        assertEquals(planned.line.size, imported.line.size)
        planned.line.zip(imported.line).forEach { (a, b) -> assertTrue(abs(a.lat - b.lat) < 1e-7 && abs(a.lon - b.lon) < 1e-7) }
        assertEquals(listOf(LegMode.IMPORTED), imported.legs.map { it.mode })
        assertTrue(imported.legs.single().strokes().single().straight)
        assertEquals(0.0, imported.followedShare)
    }

    @Test fun namedStopsAndWarningsReturnWithoutAddingSegmentsOrDrawingAcrossGaps() {
        val p = (0..5).map { Pt(-40.0, 170.0 + it * .125, 17.5 + it, 1700000000100L + it) }
        val r = SavedRoute("a", "Stream", listOf(p[0],p[2],p[5]), listOf(
            Leg(LegMode.FOLLOWS_LINE,p.take(3),runs=listOf(
                LegRun(0,RunKind.ROAD_METALLED.code,2.0), LegRun(1,RunKind.OFF.code,3.0))),
            Leg(LegMode.FOLLOWS_LINE,p.drop(2),runs=listOf(
                LegRun(0,RunKind.OFF.code,3.0), LegRun(1,RunKind.ROUTE.code,2.0,closed=true),
                LegRun(2,RunKind.FERRY.code,4.0))),
        ),1,1,pointNames=mapOf(0 to "Tūī",1 to "Bridge",2 to "Camp"))
        val xml = Exchange.routeGpx(r)
        assertEquals(1, Regex("Bushline straight").findAll(xml).count())
        val saved = import(xml)
        assertEquals(1, Exchange.segments(saved.legs).size)
        assertEquals(p,Exchange.segments(saved.legs).single())
        assertEquals(r.pointNames,saved.pointNames)
        assertEquals(listOf(false,true,true,false,false),saved.legs.flatMap { it.strokes() }.map { it.straight })
        assertEquals(RunKind.ROUTE.code,saved.legs[1].runs[1].kind)
        assertTrue(saved.legs[1].runs[1].closed)
        assertEquals(RunKind.FERRY.code,saved.legs[1].runs.last().kind)
        assertEquals(saved.length,saved.legs.sumOf { leg -> leg.runs.sumOf { it.metres } },0.01)
        assertEquals(xml,Exchange.routeGpx(saved))
        assertTrue(draft("x.gpx" to xml).initial(LibraryFile(routes=listOf(saved))).lines.isEmpty())
        assertTrue(import(xml.replace("creator=\"Bushline\"","creator=\"Other\"")).legs.single().runs.isEmpty())
        assertTrue(GpxReader.read(xml.encodeToByteArray(), GpxLimits(maxChanges=1)) is GpxResult.Failed)
    }

    @Test fun sameLengthAndEndpointsDoNotHideADifferentTrackOrANewerWalk() {
        fun xml(lon: String, sec: Int) = """<gpx><trk><trkseg>
            <trkpt lat="-40" lon="170"/><trkpt lat="-40.5" lon="$lon"><time>2020-10-10T11:11:${sec}Z</time></trkpt>
            <trkpt lat="-41" lon="172"/></trkseg></trk></gpx>"""
        val old = LibraryFile(routes=listOf(import(xml("171",15))))
        assertTrue(draft("a" to xml("171",15)).initial(old).lines.isEmpty())
        assertEquals(setOf(0), draft("b" to xml("171",16)).initial(old).lines)
        assertEquals(setOf(0), draft("c" to xml("170",15)).initial(old).lines)
    }

    private fun assertIsRead(s: String) = (GpxReader.read(s.encodeToByteArray()) as GpxResult.Read).file

    @Test fun partsSplitAtGapsAndTheProfileLeavesTheGapOut() {
        val r = import(GpxSamples.GARMIN)
        val parts = RoutePlanner.parts(r.legs)
        assertEquals(2, parts.size)
        val profile = nz.bushline.shared.route.ElevationProfile.fromParts(parts.map { RoutePlanner.line(it) })!!
        assertEquals(r.length, profile.length, 1e-6)
        assertEquals((512.88 - 457.21) + (1001.62 - 705.40), profile.ascent, 1e-6)
    }

    @Test fun simplifyingKeepsTheEndsAndStaysCloseToTheLine() {
        val pts = (0 until 50_000).map { LatLon(-41.0 + it * 2e-6, 173.0 + kotlin.math.sin(it / 500.0) * 0.001) }
        val s = RoutePlanner.simplify(pts, 2_000)
        assertTrue(s.size <= 2_000, "${s.size}")
        assertEquals(pts.first(), s.first()); assertEquals(pts.last(), s.last())
        val worst = pts.filterIndexed { i, _ -> i % 97 == 0 }.maxOf { nz.bushline.shared.geo.Polyline.distanceTo(it, s) }
        assertTrue(worst < 10.0, "worst $worst m")
        assertTrue(RoutePlanner.simplify(pts.take(10), 20) === pts.take(10) || RoutePlanner.simplify(pts.take(10), 20) == pts.take(10))
    }
}
