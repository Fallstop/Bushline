package nz.bushline.shared.watch

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.watch.WristWalk.Point
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What a watch recorded, or its phone script made, as the Library takes it over. */
class WristTest {
    private fun fix(time: Long, e: Int, n: Int, height: Int?, starts: Boolean = false) = Point(time, NztmPoint(e.toDouble(), n.toDouble()), height, starts)

    @Test fun aWalkIsReadAsItsBytesAreDescribed() {
        val hex = "01" + "044c6f6f70" + "e8030000" + "58020000" + "6400" + "3200" +
            // 1,766,900,000 s, 1,600,000 E, 5,400,000 N, 812 m, and where a line starts.
            "c18486950d" + "80a8c301" + "80979305" + "d90c" +
            // Ten seconds on, 12 m east and 7 m south, 3 m lower.
            "14" + "18" + "0d" + "06" +
            // Without a height, and the next one then counts from 0.
            "0a" + "02" + "00" + "00" + "0b" + "01" + "02" + "0a"
        val walk = WristWalk.decode(hex.hexToByteArray())
        assertEquals(listOf("Loop", 1000L, 600L, 100, 50), listOf(walk.name, walk.metres, walk.seconds, walk.climb, walk.descent))
        assertEquals(listOf(fix(1_766_900_000, 1_600_000, 5_400_000, 812, starts = true), fix(1_766_900_010, 1_600_012, 5_399_993, 809),
            fix(1_766_900_015, 1_600_013, 5_399_993, null), fix(1_766_900_020, 1_600_012, 5_399_994, -5, starts = true)), walk.points)
        // The last point is cut short, as when the script lost the end of it.
        assertEquals(walk.points.dropLast(1), WristWalk.decode(hex.dropLast(2).hexToByteArray()).points)
        assertFailsWith<IllegalArgumentException> { WristWalk.decode(hex.take(20).hexToByteArray()) }
        assertFailsWith<IllegalArgumentException> { WristWalk.decode(("02" + hex.drop(2)).hexToByteArray()) }
        assertEquals(emptyList(), WristWalk.decode(hex.take(2 * 18).hexToByteArray()).points)
    }

    @Test fun aRouteIsReadAsItWasWritten() {
        val cases = golden("routes.json").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val given = case.getValue("input").jsonObject
            val blob = case.text("hex").hexToByteArray()
            val route = WatchRoute.decode(blob)
            val name = given.text("name")
            assertTrue(name.startsWith(route.name))
            assertEquals(given.text("loop"), "${route.loop}", name)
            val figures = listOf("metres", "climb", "descent", "minutes").map { given.number(it).roundToLong().toDouble() }
            assertEquals(figures, listOf(route.metres, route.climb, route.descent, route.minutes), name)
            // A long one is written in steps of a few metres.
            given.array("points").flatMap { it.numbers() }.zip(route.points.toList()).forEach { (a, b) -> assertEquals(a, b, 8.0, name) }
            assertEquals(given.array("points").size, route.points.size / 2)
            assertEquals(given.getValue("heights").numbers().map { it.roundToInt().toDouble() }, route.heights, name)
            assertEquals(given.objects("stops").map { it.number("kind").toInt() to it.number("id").toLong() }, route.stops.map { it.kind to it.id }, name)
            assertEquals(given.marks().map { it.kind to it.to.roundToLong().toDouble() }.toSet(), route.marks.map { it.kind to it.to }.toSet(), name)
            assertFailsWith<IllegalArgumentException> { WatchRoute.decode(blob.copyOf(blob.size - 1)) }
            assertFailsWith<IllegalArgumentException> { WatchRoute.decode(blob + 0) }
        }
    }

    private fun route(vararg xy: Int, stops: List<WatchRoute.Stop> = emptyList(), marks: List<WatchRoute.Mark> = emptyList()) = WatchRoute(
        "Ridge", xy.toList().chunked(2).zipWithNext { (a, b), (c, d) -> hypot((c - a).toDouble(), (d - b).toDouble()) }.sum(), 0.0, 0.0, 0.0, false,
        DoubleArray(xy.size) { xy[it] + if (it % 2 == 0) 1_600_000.0 else 5_400_000.0 }, stops = stops, marks = marks)
    private fun SavedRoute.east(point: Pt) = Math.round(Nztm.forward(point.latLon).easting - 1_600_000).toInt()
    private fun SavedRoute.lines() = parts.map { part -> part.map { Math.round(Nztm.forward(it).easting - 1_600_000).toInt() } }

    @Test fun aRouteBecomesAnImportedOneWithItsNamesAndGaps() {
        val saved = route(0, 0, 1000, 0, 2000, 0, 3000, 0, 4000, 0,
            stops = listOf(WatchRoute.Stop(500.0, WatchRoute.WAYPOINT, 0, "Ford"), WatchRoute.Stop(1000.0, WatchRoute.HUT, 7, "A Hut"),
                WatchRoute.Stop(3000.0, WatchRoute.WAYPOINT or WatchRoute.HAS_ALERT, 0, "Lunch"), WatchRoute.Stop(4000.0, WatchRoute.FINISH, 0, "Finish")),
            marks = listOf(WatchRoute.Mark(1500.0, 2000.0, WatchRoute.NO_TRACK), WatchRoute.Mark(0.0, 1000.0, WatchRoute.CLOSED))).saved("watch-1", 9)
        assertEquals(listOf(listOf(0, 500, 1000, 1500), listOf(2000, 3000, 4000)), saved.lines())
        assertEquals(listOf(0, 500, 1500, 2000, 3000, 4000), saved.waypoints.map { saved.east(it) })
        assertEquals(mapOf(1 to "Ford", 4 to "Lunch"), saved.pointNames)
        assertEquals(listOf(LegMode.IMPORTED, LegMode.IMPORTED, LegMode.STRAIGHT, LegMode.IMPORTED, LegMode.IMPORTED), saved.legs.map { it.mode })
        assertEquals(listOf<Any?>("watch-1", "Ridge", 9L, 9L, 9L, null), listOf(saved.id, saved.name, saved.createdMillis, saved.updatedMillis, saved.imported?.importedMillis, saved.imported?.file))
        // As for any other route of the Library, a gap is no distance.
        assertEquals(3500.0, saved.length, 10.0)
    }

    /** The script names the end after a place that is marked there. */
    @Test fun theNameOfTheEndIsKept() {
        fun names(end: String) = route(0, 0, 1000, 0, stops = listOf(WatchRoute.Stop(1000.0, WatchRoute.FINISH, 0, end))).saved("watch-1", 9).pointNames
        assertEquals(mapOf(1 to "Car park"), names("Car park"))
        assertEquals(emptyMap(), names("Finish"))
    }

    @Test fun aPlainRouteIsOneLegAndOneWithGapsAtItsEndsKeepsTheRest() {
        val plain = route(0, 0, 1000, 10, 2000, 0).saved("watch-1", 9)
        assertEquals(listOf(LegMode.IMPORTED), plain.legs.map { it.mode })
        assertEquals(listOf(listOf(0, 1000, 2000)), plain.lines())
        val ends = route(0, 0, 1000, 0, 2000, 0, 3000, 0, marks = listOf(WatchRoute.Mark(0.0, 1000.0, WatchRoute.NO_TRACK), WatchRoute.Mark(2000.0, 3000.0, WatchRoute.NO_TRACK)))
        assertEquals(listOf(listOf(1000, 2000)), ends.saved("watch-1", 9).lines())
        // A route that is a gap and no more is still a line.
        assertEquals(listOf(listOf(0, 1000)), route(0, 0, 1000, 0, marks = listOf(WatchRoute.Mark(0.0, 1000.0, WatchRoute.NO_TRACK))).saved("watch-1", 9).lines())
    }

    @Test fun aWalkIsSettledWithinEachOfItsLines() {
        fun line(vararg east: Int) = east.map { NztmPoint(it.toDouble(), 0.0) }
        val walked = WatchLine.walked(listOf(line(0, 5, 14, 20, 30, 31), line(500, 505), line(900)))
        // The ends of each line stay, however near they are.
        assertEquals(listOf(0, 20, 31, 500, 505, 900), walked.points.map { it.easting.toInt() })
        assertEquals(listOf(3, 5), walked.breaks)
    }
}
