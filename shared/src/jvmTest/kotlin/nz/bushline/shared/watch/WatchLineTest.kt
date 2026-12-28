package nz.bushline.shared.watch

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.RecordedPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The golden lines are described by the watch app's phone script: pebble/test/lines.test.ts. */
class WatchLineTest {
    private val golden = golden("lines.json").jsonObject
    private fun point(e: Double, n: Double) = NztmPoint(e, n)
    private fun straight(metres: Int, step: Int = 50) = (0..metres / step).map { point(1_600_000.0 + it * step, 5_400_000.0) }
    private fun spot(kind: Int, id: Long, along: Double, away: Double, name: String = "Hut", flags: Int = 0) =
        WatchSpot(kind, id, name, point(1_600_000 + along, 5_400_000 + away), flags)

    private fun told(o: JsonObject) = WatchTold(o.text("name"), o["metres"]?.jsonPrimitive?.content?.toDouble(), o.marks(),
        o.objects("spots").map { s -> WatchSpot(s.number("kind").toInt(), s.number("id").toLong(), s.text("name"), s.getValue("at").numbers().let { (e, n) -> point(e, n) }) },
        o.text("loops") == "true", o["finish"]?.jsonPrimitive?.content ?: "Finish")

    @Test fun linesAreDescribedAsThePhoneScriptDoes() {
        for (case in golden.objects("lines")) {
            val line = WatchLine(case.array("points").map { p -> p.numbers().let { (e, n) -> point(e, n) } }, case.getValue("breaks").numbers().map { it.toInt() })
            assertEquals(case.text("hex"), line.route(told(case)).encodeSimplified()?.toHexString(), case.text("name"))
        }
    }

    @Test fun theWayBackIsTheScriptsOwn() {
        for (case in golden.objects("walks")) {
            val runs = case.array("runs").map { run -> run.jsonArray.map { p -> p.numbers().let { (lon, lat, time) -> RecordedPoint(LatLon(lat, lon), time.toLong(), 5.0) } } }
            assertEquals(case.text("hex"), WayBack(runs).route(null, emptyList())?.encodeSimplified()?.toHexString(), case.text("name"))
        }
    }

    @Test fun theWayBackHasTheHutsAndTheGroundOfTheOtherDirection() {
        val runs = listOf(List(101) { RecordedPoint(LatLon(-41.0, 174.0 + it * 0.0002), it * 12_000L, 5.0) })
        val back = WayBack(runs)
        val start = back.line.points.last()
        val hut = WatchSpot(WatchRoute.HUT, 9, "Hut", NztmPoint(start.easting - 40, start.northing), WatchRoute.HAS_ALERT)
        val route = assertNotNull(back.route(WatchGround(0.0, 300.0, List(WatchRoute.HEIGHTS) { 400.0 - it }), listOf(hut)))
        assertEquals(listOf(WatchRoute.Stop(route.metres, WatchRoute.HUT or WatchRoute.HAS_ALERT, 9, "Hut")), route.stops)
        assertEquals(300.0, route.descent)
        assertEquals(400.0, route.heights.first())
        assertNull(WayBack(emptyList()).route(null, emptyList()))
        assertNull(WayBack(listOf(runs[0].take(1))).route(null, emptyList()))
        assertNull(WayBack(listOf(List(50) { runs[0][0].copy(wallMillis = it * 5000L) })).route(null, emptyList()))
    }

    @Test fun aStopSaysWhatThereIsToWarnOfAndWhetherItLiesOffTheLine() {
        val spots = listOf(spot(WatchRoute.HUT, 1, 500.0, 120.0, flags = WatchRoute.IS_CLOSED), spot(WatchRoute.CAMPSITE, 2, 1000.0, 90.0),
            // Named by whoever drew the line, it is nowhere the watch knows of.
            spot(WatchRoute.WAYPOINT, 0, 1500.0, 140.0, "Lookout"), spot(WatchRoute.HUT, 3, 2050.0, 140.0, flags = WatchRoute.HAS_ALERT))
        val route = WatchLine(straight(2000)).route(WatchTold("Out", spots = spots))
        assertEquals(listOf(0xa0, 1, 14, 0x40), route.stops.map { it.kind })
        assertEquals(listOf(500.0, 1000.0, 1500.0, 2000.0), route.stops.map { it.along })
    }

    @Test fun thePhonesOwnLengthStandsAndEverythingAlongMovesWithIt() {
        val line = WatchLine(straight(2000))
        val told = WatchTold("Out", 2100.0, listOf(WatchRoute.Mark(1000.0, 1500.0, WatchRoute.CLOSED)), listOf(spot(WatchRoute.HUT, 1, 1000.0, 0.0)))
        val route = line.route(told, WatchGround(100.0, 50.0, List(WatchRoute.HEIGHTS) { it.toDouble() }))
        assertEquals(listOf(1050.0, 2100.0), route.stops.map { it.along })
        assertEquals(WatchRoute.Mark(1050.0, 1575.0, WatchRoute.CLOSED), route.marks.single())
        // 4 km an hour, and half the time for 300 m up and 500 m down an hour.
        assertEquals(60 * (2.1 / 4 + (100.0 / 300 + 50.0 / 500) / 2), route.minutes, 1e-9)
        assertEquals(2000.0, line.route(WatchTold("Out", 3000.0)).metres)
    }

    @Test fun namesAreShortenedAtAWord() {
        assertEquals("Finishing Post Hut", WatchLine.shorten("Finishing Post Hut (Private, book with the club)", 30))
        assertEquals("Track over the saddle", WatchLine.shorten("Track over the saddle to the valley, and back", 25))
        assertEquals("Ōtamatea", WatchLine.shorten("Ōtamatea", 9))
        assertEquals("Oneveryverylongwordofathing", WatchLine.shorten("Oneveryverylongwordofathing", 9))
    }
}
