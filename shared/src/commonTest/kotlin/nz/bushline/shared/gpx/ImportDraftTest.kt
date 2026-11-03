package nz.bushline.shared.gpx

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.LegMode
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
