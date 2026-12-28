package nz.bushline.shared.watch

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchRouteTest {
    private fun cases(name: String) = golden(name).jsonArray.map { it.jsonObject }
    private fun route(o: JsonObject) = WatchRoute(o.text("name"), o.number("metres"), o.number("climb"), o.number("descent"), o.number("minutes"),
        o.text("loop") == "true", o.array("points").flatMap { it.numbers() }.toDoubleArray(), o.getValue("heights").numbers(),
        o.objects("stops").map { WatchRoute.Stop(it.number("along"), it.number("kind").toInt(), it.number("id").toLong(), it.text("name")) }, o.marks())

    private fun plain(vararg points: Double, metres: Double = 1000.0, heights: List<Double> = emptyList(), marks: List<WatchRoute.Mark> = emptyList()) =
        WatchRoute("", metres, 0.0, 0.0, 0.0, false, points, heights, marks = marks)

    @Test fun routesMatchTheWatchsOwnByteForByte() {
        val given = cases("routes.json")
        val simplified = cases("simplified.json")
        assertTrue(given.isNotEmpty() && simplified.isNotEmpty())
        for (case in given) case.getValue("input").jsonObject.let { assertEquals(case.text("hex"), route(it).encode()?.toHexString(), it.text("name")) }
        for (case in simplified) case.getValue("input").jsonObject.let { assertEquals(case.text("hex"), route(it).encodeSimplified()?.toHexString(), it.text("name")) }
    }

    @Test fun whatIsTooLongIsMadeCoarserUntilItFits() {
        var east = 1_600_000.0
        var north = 5_400_000.0
        val winding = DoubleArray(200_000)
        for (i in 0 until 100_000) {
            winding[2 * i] = east
            winding[2 * i + 1] = north
            val turn = sin(i / 3.0) * 1.5 + sin(i / 50.0) * 2
            east += 20 * cos(turn)
            north += 20 * sin(turn)
        }
        val long = plain(*winding, metres = 2e6, heights = List(WatchRoute.HEIGHTS) { -5.0 })
        assertTrue(assertNotNull(long.encodeSimplified()).size in 1000..4096)
        assertNull(long.encodeSimplified(coarsest = 5.0))
        assertNull(long.encode())
    }

    @Test fun aRouteThatGoesNowhereIsRefused() {
        assertFailsWith<IllegalArgumentException> { plain(1.0, 1.0) }
        assertFailsWith<IllegalArgumentException> { plain(5.0, 5.0, 5.0, 5.0).encodeSimplified() }
        assertFailsWith<IllegalArgumentException> { plain(0.0, 0.0, 50.0, 0.0, metres = 0.2).encode() }
    }

    @Test fun tooManyMarksAreJoinedAndNoneIsLost() {
        val marks = List(60) { WatchRoute.Mark(it * 100.0, it * 100.0 + if (it % 2 == 0) 90 else 10, if (it % 4 < 2) 1 else 2) }
        val blob = assertNotNull(plain(0.0, 0.0, 6000.0, 0.0, metres = 6000.0, marks = marks).encodeSimplified())
        // At the end: how many, and nine bytes for each.
        val count = 24
        val from = blob.size - 9 * count
        assertEquals(count, blob[from - 1].toInt())
        fun u32(at: Int) = (0..3).sumOf { (blob[at + it].toInt() and 255) shl (8 * it) }
        val told = List(count) { WatchRoute.Mark(u32(from + 9 * it).toDouble(), u32(from + 9 * it + 4).toDouble(), blob[from + 9 * it + 8].toInt()) }
        for (mark in marks) assertTrue(told.any { it.kind == mark.kind && it.from <= mark.from && it.to >= mark.to }, "$mark")
    }
}
