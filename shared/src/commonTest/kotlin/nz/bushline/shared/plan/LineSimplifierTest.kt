package nz.bushline.shared.plan

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.*

class LineSimplifierTest {
    @Test fun aRepeatedSharpBendDoesNotCollapseToItsTwoEndsOrConsumeTheBudgetAtOneEnd() {
        val points = List(6500) { LatLon(-41.0 + .000002 * it, 173.7 + .00031 * (it % 2)) }
        val reduced = RoutePlanner.simplify(points, 1300)
        assertEquals(1300, reduced.size)
        assertSame(points.first(), reduced.first())
        assertSame(points.last(), reduced.last())
        for (i in points.indices step 29) assertTrue(Polyline.distanceTo(points[i], reduced) < 2.5)
        val display = RoutePlanner.displayIndices(points)?.map(points::get) ?: points
        for (i in points.indices step 29) assertTrue(Polyline.distanceTo(points[i], display) < 0.51)
    }

    @Test fun dateLineIsLocalAndAClosedLoopStaysClosed() {
        val across = List(5001) { LatLon(-42.0, (179.99 + it * .000004).let { lon -> if (lon > 180) lon - 360 else lon }) }
        assertContentEquals(intArrayOf(0, across.lastIndex), RoutePlanner.displayIndices(across))
        val loop = List(30_000) {
            val t = 2 * PI * it / 30_000
            LatLon(-43.0 + .003 * sin(t), 173.7 + .004 * cos(t))
        }.let { it + it.first() }
        val outline = RoutePlanner.simplify(loop, 18)
        assertEquals(loop.first(), outline.first())
        assertEquals(outline.first(), outline.last())
        assertTrue(Polyline.length(outline) > .99 * Polyline.length(loop))
        assertEquals(listOf(loop.first(), loop.last()), RoutePlanner.simplify(loop, 2))
        assertFailsWith<IllegalArgumentException> { RoutePlanner.simplify(loop, 1) }
    }
}
