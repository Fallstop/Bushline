package nz.bushline.app.panels

import nz.bushline.shared.tileapi.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AreaFrameTest {
    private fun ring(west: Double, east: Double, north: Double = -36.8, south: Double = -37.4) =
        listOf(Point(west, north), Point(east, north), Point(east, south), Point(west, south))

    @Test fun theFrameGivesWayToATallerSheetAndNeverTakesTheRoomBack() {
        val edge = HighestEdge()
        assertEquals(listOf(490f, 470f, 470f, 470f, 450f), listOf(490f, 470f, 490f, 470f, 450f).map(edge::with))
    }

    @Test fun roundingInTheProjectionIsNotANewArea() {
        val held = ring(174.0, 174.6)
        assertSame(held, steadyRing(held, ring(174.0 + 1e-9, 174.6 - 1e-9)))
        val moved = ring(174.001, 174.601)
        assertSame(moved, steadyRing(held, moved))
        assertSame(moved, steadyRing(null, moved))
    }

    @Test fun aFrameAcrossTheDateLineStillFollowsTheMap() {
        val moved = ring(179.81, -179.79)
        assertSame(moved, steadyRing(ring(179.8, -179.8), moved))
    }
}
