package nz.bushline.shared.plan

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlanTest {
    // An L-shaped track: east 1.1 km, then north 1.1 km.
    private val corner = LatLon(-41.0, 173.0)
    private val track = Snappable("doc:T/part-1", "Test Track", listOf(LatLon(-41.0, 172.987), corner, LatLon(-40.99, 173.0)))
    private val graph = LineGraph(listOf(track))

    @Test fun legFollowsTheTrackRoundTheCornerWhenBothEndsAreOnIt() {
        val from = LatLon(-41.0001, 172.990)
        val to = LatLon(-40.995, 173.0001)
        val leg = RoutePlanner.leg(from, to, graph)
        assertEquals(LegMode.FOLLOWS_LINE, leg.mode)
        assertTrue(leg.points.any { Geodesy.distance(it.latLon, corner) < 0.5 }, "leg should pass through the corner")
        assertTrue(leg.length > Geodesy.distance(from, to) * 1.3)
    }

    @Test fun legRunsBackwardsAlongTheTrackWhenTravelIsReversed() {
        val leg = RoutePlanner.leg(LatLon(-40.995, 173.0), LatLon(-41.0, 172.990), graph)
        assertEquals(LegMode.FOLLOWS_LINE, leg.mode)
        assertTrue(leg.points.first().lat > leg.points.last().lat)
    }

    @Test fun legIsStraightWhenOneEndIsOffTheTrackOrFollowingIsOff() {
        val off = LatLon(-41.01, 172.99)
        assertEquals(LegMode.STRAIGHT, RoutePlanner.leg(LatLon(-41.0, 172.99), off, graph).mode)
        assertEquals(LegMode.STRAIGHT, RoutePlanner.leg(LatLon(-41.0, 172.99), LatLon(-40.995, 173.0), graph, follow = false).mode)
    }

    @Test fun legsCrossJunctionsBetweenSeparateRecordsButNeverBridgeGaps() {
        // A second record starting at the first one's corner, heading east; a third 50 m away from both.
        val branch = Snappable("doc:B/part-1", "Branch", listOf(corner, LatLon(-41.0, 173.012)))
        val island = Snappable("doc:I/part-1", "Island", listOf(LatLon(-41.0, 173.0126), LatLon(-41.0, 173.02)))
        val g = LineGraph(listOf(track, branch, island))
        val joined = RoutePlanner.leg(LatLon(-41.0, 172.99), LatLon(-41.0, 173.008), g)
        assertEquals(LegMode.FOLLOWS_LINE, joined.mode)
        assertEquals(listOf("doc:T/part-1", "doc:B/part-1"), joined.lineIds)
        assertEquals(LegMode.STRAIGHT, RoutePlanner.leg(LatLon(-41.0, 173.008), LatLon(-41.0, 173.015), g).mode)
    }

    @Test fun anEndMeetingTheMiddleOfALongSegmentJoinsIt() {
        // One straight 1.7 km segment with no vertex near the junction, and a side track ending 5 m south of it, square on.
        val main = Snappable("doc:M/part-1", "Main", listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.02)))
        val side = Snappable("doc:S/part-1", "Side", listOf(LatLon(-41.01, 173.01), LatLon(-41.000045, 173.01)))
        val g = LineGraph(listOf(main, side))
        val leg = RoutePlanner.leg(LatLon(-41.005, 173.01), LatLon(-41.0, 173.018), g)
        assertEquals(LegMode.FOLLOWS_LINE, leg.mode)
        assertEquals(listOf("doc:S/part-1", "doc:M/part-1"), leg.lineIds)
        assertTrue(leg.length < Geodesy.distance(LatLon(-41.005, 173.01), LatLon(-41.0, 173.01)) + Geodesy.distance(LatLon(-41.0, 173.01), LatLon(-41.0, 173.018)) + 10)
        // The same end 15 m away is a gap, not a junction.
        val apart = Snappable("doc:S/part-1", "Side", listOf(LatLon(-41.01, 173.01), LatLon(-41.000135, 173.01)))
        assertEquals(LegMode.STRAIGHT, RoutePlanner.leg(LatLon(-41.005, 173.01), LatLon(-41.0, 173.018), LineGraph(listOf(main, apart))).mode)
    }

    @Test fun linesThatOnlyPassCloseMidwayAreNeverConnected() {
        // Two records ~8 m apart for their whole length (opposite riverbanks), neither ending near the other.
        val north = Snappable("doc:N/part-1", "North bank", listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.005), LatLon(-41.0, 173.01)))
        val south = Snappable("doc:S/part-1", "South bank", listOf(LatLon(-41.00007, 172.999), LatLon(-41.00007, 173.005), LatLon(-41.00007, 173.011)))
        val g = LineGraph(listOf(north, south))
        assertEquals(LegMode.STRAIGHT, RoutePlanner.leg(LatLon(-41.0, 173.001), LatLon(-41.00007, 173.009), g).mode)
    }

    @Test fun followingLegsReachOffTrackWaypointsAndLineStaysContinuous() {
        val hut = LatLon(-41.0002, 172.990)   // ~22 m off the track
        val onTrack = LatLon(-40.995, 173.0)
        val leg = RoutePlanner.leg(hut, onTrack, graph)
        assertEquals(LegMode.FOLLOWS_LINE, leg.mode)
        assertEquals(hut, leg.points.first().latLon)
        val far = LatLon(-41.02, 172.98)
        val legs = RoutePlanner.legs(listOf(far, hut, onTrack), graph)
        assertEquals(listOf(LegMode.STRAIGHT, LegMode.FOLLOWS_LINE), legs.map { it.mode })
        val line = RoutePlanner.line(legs)
        // Every vertex of both legs survives, so export draws exactly what was planned.
        assertEquals(legs[0].points.size + legs[1].points.size - 1, line.size)
        assertTrue(Geodesy.distance(line[1], hut) < 0.01 && Geodesy.distance(line[2], hut) > 1.0)
    }

    @Test fun tapsSnapOntoANearbyLineOnly() {
        val near = LatLon(-41.0002, 172.995)
        assertTrue(Geodesy.distance(RoutePlanner.snap(near, listOf(track)), LatLon(-41.0, 172.995)) < 1.0)
        val far = LatLon(-41.003, 172.995)
        assertEquals(far, RoutePlanner.snap(far, listOf(track)))
    }

    @Test fun routeLineJoinsLegsWithoutRepeatingSharedPoints() {
        val pts = listOf(LatLon(-41.02, 172.98), LatLon(-41.02, 172.99), LatLon(-41.03, 172.99))
        val legs = RoutePlanner.legs(pts, null)
        assertEquals(3, RoutePlanner.line(legs).size)
        val route = SavedRoute("r", "R", pts.map(Pt::of), legs, 1, 1)
        assertEquals(0.0, route.followedShare)
        assertTrue(route.length > 1900)
    }

    @Test fun libraryRoundTripsAndRejectsUnknownSchema() {
        val f = LibraryFile(places = listOf(SavedPlace("p", "Camp", Pt(-41.0, 173.0), createdMillis = 5)),
            layers = listOf(UserLayer("l", "Hillshade", UserLayer.Kind.TILES, url = "https://t.example/{z}/{x}/{y}.png")))
        assertEquals(f, LibraryCodec.decode(LibraryCodec.encode(f)))
        assertTrue(runCatching { LibraryCodec.decode("""{"schemaVersion":2}""") }.isFailure)
    }

    @Test fun tileUrlsMustBeHttpsTemplates() {
        assertTrue(UserLayer.validTileUrl("https://tiles.example.nz/{z}/{x}/{y}.png"))
        assertTrue(!UserLayer.validTileUrl("http://tiles.example.nz/{z}/{x}/{y}.png"))
        assertTrue(!UserLayer.validTileUrl("https://tiles.example.nz/{z}/{x}.png"))
    }

    @Test fun pastedCoordinatesInEveryCommonFormParse() {
        val hut = LatLon(-40.96512, 173.05987)
        assertNear(hut, Exchange.parse("-40.96512, 173.05987"))
        assertNear(hut, Exchange.parse("40.96512 S 173.05987 E"))
        val g = Nztm.forward(hut)
        assertNear(hut, Exchange.parse("E ${g.easting.toLong()} N ${g.northing.toLong()}"), 2.0)
        assertNear(hut, Exchange.parse("${g.northing.toLong()} ${g.easting.toLong()}"), 2.0)
        assertNull(Exchange.parse("Anchorage Hut"))
        assertNull(Exchange.parse("12 34 56"))
        assertNull(Exchange.parse("2200000 4700000"), "grid pair that inverts past 180° is no match, not a crash")
    }

    @Test fun gpxKeepsGapsAsSeparateSegmentsAndEscapesNames() {
        val runs = listOf(listOf(RecordedPoint(LatLon(-41.0, 173.0), 0, 5.0)), listOf(RecordedPoint(LatLon(-41.001, 173.0), 60_000, 5.0)))
        val gpx = Exchange.recordingGpx(RecordingSummary("s", "Tom & Jerry <walk>", 0, 60_000, runs, true))
        assertEquals(2, Regex("<trkseg>").findAll(gpx).count())
        assertTrue("Tom &amp; Jerry &lt;walk&gt;" in gpx)
        assertTrue("<time>1970-01-01T00:01:00Z</time>" in gpx)
    }

    @Test fun streamedGpxKeepsPointNamesAndDoesNotRepeatTheSharedVertex() {
        val points = listOf(Pt(-41.1, 173.0), Pt(-41.2, 173.0), Pt(-41.3, 173.0))
        val route = SavedRoute("r", "Across & back", points,
            points.zipWithNext { a, b -> Leg(LegMode.STRAIGHT, listOf(a, b)) }, 0, 1,
            pointNames = mapOf(0 to "Tūī <Hut>", 2 to "Camp"))
        val output = StringBuilder()
        Exchange.writeRoute(route, output)
        val gpx = output.toString()
        assertEquals(Exchange.routeGpx(route), gpx)
        assertEquals(1, Regex("<trkseg>").findAll(gpx).count())
        assertEquals(3, Regex("<trkpt ").findAll(gpx).count())
        assertTrue("<name>Tūī &lt;Hut&gt;</name><type>Route point</type>" in gpx)
        assertEquals(listOf(points), Exchange.segments(route.legs))
    }

    @Test fun isoTimestampsMatchKnownDates() {
        assertEquals("2026-11-01T05:45:56Z", Exchange.iso(1_793_511_956_000))
        assertEquals("2024-02-29T23:59:59Z", Exchange.iso(1_709_251_199_000))
    }

    @Test fun placeTextCarriesGridLatLonAndALink() {
        val t = Exchange.placeText("Camp", LatLon(-40.96512, 173.05987))
        assertTrue("-40.965120, 173.059870" in t)
        assertTrue("NZTM E 1" in t)
        assertTrue(t.contains("openstreetmap.org"))
    }

    private fun assertNear(want: LatLon, got: LatLon?, metres: Double = 0.5) {
        assertNotNull(got)
        assertTrue(Geodesy.distance(want, got) < metres, "$got is ${Geodesy.distance(want, got)} m from $want")
    }

    @Test fun aNetworkLegKeepsWhatEachStretchRunsOver() {
        val a = LatLon(-39.30, 175.50); val b = LatLon(-39.30, 175.51); val c = LatLon(-39.31, 175.51); val hut = LatLon(-39.311, 175.511)
        val leg = NetworkLeg.of(a, hut, followed = true, pieces = listOf(
            NetworkPiece(RunKind.FOOT_TRACK.code, 0b0100_0011, "Round the Mountain Track", 860.0, listOf(a, b)),
            NetworkPiece(RunKind.ROAD_SEALED.code, 0b101, "Ohakune Mountain Road", 1110.0, listOf(b, c)),
            NetworkPiece(RunKind.OFF.code, 0, null, 140.0, listOf(c, hut)),
        ))
        assertEquals(LegMode.FOLLOWS_LINE, leg.mode)
        assertEquals(listOf(a, b, c, hut), leg.points.map { it.latLon })
        assertEquals(listOf(0, 1, 2), leg.runs.map { it.start })
        assertEquals(2, leg.runs[0].doc, "DOC's category rides in the flags")
        assertEquals(0, leg.runs[1].doc)
        assertEquals(listOf(false, true, false), leg.runs.map { it.closed })
        assertEquals(listOf(listOf(a, b), listOf(b, c), listOf(c, hut)), leg.runLines().map { r -> r.second.map { it.latLon } })
        assertEquals(1970.0, leg.onNetwork)
        // Saved and read back, the runs are still there; a leg without any writes none.
        val file = LibraryFile(routes = listOf(SavedRoute("r", "n", listOf(Pt.of(a), Pt.of(hut)), listOf(leg, Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))), 0, 0)))
        val text = LibraryCodec.encode(file)
        assertEquals(leg, LibraryCodec.decode(text).routes[0].legs[0])
        assertEquals(1, Regex("\"runs\"").findAll(text).count())
    }

    @Test fun aNetworkThatDidNotHelpGivesAStraightLeg() {
        val a = LatLon(-39.30, 175.50); val b = LatLon(-39.30, 175.51)
        val leg = NetworkLeg.of(a, b, followed = false, pieces = listOf(NetworkPiece(RunKind.OFF.code, 0, null, 860.0, listOf(a, b))))
        assertEquals(Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b))), leg)
        assertEquals(listOf(null), leg.runLines().map { it.first })
    }
}
