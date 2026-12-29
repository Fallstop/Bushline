package nz.bushline.app.map

import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.positionTarget
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Test

class MapFocusTest {
    private val first = MapCommand.Frame(175.1, -41.0, 175.3, -40.4)
    private val final = first.copy(east = 175.4)
    private val update = MapCommand.Refine(first, final)
    private val focus = MapFocus(2f)

    @Test fun scrubLeavesVisibleMarkersAloneAndRespectsTheSheetAndCompass() {
        val pad = doubleArrayOf(100.0, 200.0, 80.0, 1000.0)
        fun hidden(x: Int, y: Int) = focus.cursorHidden(x.toFloat(), y.toFloat(), 1080, 2400, pad)
        assertFalse(hidden(500, 900))
        assertFalse(hidden(155, 1355))
        assertTrue(hidden(875, 1300)) // Below Locate.
        assertTrue(hidden(500, 1401))
        assertTrue(hidden(500, 205))
        assertTrue(hidden(112, 700))
        assertTrue(hidden(986, 750))
        assertFalse(focus.cursorHidden(-500f, -500f, 1080, 1200, pad))
        val initial = focus.revision
        focus.userMoved()
        assertTrue(focus.revision > initial)
        val moved = focus.revision
        focus.accept(first)
        assertTrue(focus.revision > moved)
    }

    @Test fun onlyCloseTopoFitsLeaveRoomForPrintedLabels() {
        var layer = Basemap.Topo
        val camera = MapFocus(2f, basemap = { layer })
        assertEquals(15.0, camera.fitZoom(first, 16.1), 0.0)
        assertEquals(13.54, camera.fitZoom(first, 13.54), 0.0)
        assertEquals(16.1, camera.fitZoom(first.copy(download = true), 16.1), 0.0)
        layer = Basemap.Aerial
        assertEquals(17.35, camera.fitZoom(first, 17.35), 0.0)
        layer = Basemap.Vector
        assertEquals(16.1, camera.fitZoom(first, 16.1), 0.0)
    }

    @Test fun positionLockAcquiresOnceThenSuppressesNoiseAtTheCurrentScale() {
        val centre = LatLon(-41.0, 174.0)
        val camera = CameraReadout(centre, 11.0, 90.0, 8.0)
        assertEquals(14.0, positionTarget(camera, centre, false)!!.minZoom, 0.0)
        assertNull(positionTarget(camera, LatLon(-41.0002, 174.0), true))
        assertNull(positionTarget(camera.copy(metersPerPixel = 0.15), LatLon(-41.00002, 174.0), true))
        assertEquals(0.0, positionTarget(camera, LatLon(-41.0006, 174.0), true)!!.minZoom, 0.0)
        var released = false
        val focus = MapFocus(2f) { released = true }
        focus.accept(first)
        focus.userMoved()
        assertTrue(released)
        assertNull(focus.target)
        assertNull(focus.accept(update))
    }

    @Test fun fitAlwaysLeavesPixelsForTheMapWhileTheKeyboardIsClosing() {
        val small = doubleArrayOf(0.0, 300.0, 0.0, 1890.0)
        val focus = MapFocus(2.625f)
        for (downloading in listOf(false, true)) {
            val padding = focus.fitPadding(small, 1080, 2400, downloading)!!
            assertTrue(padding[1] >= 300 && padding[3] >= 1890)
            assertTrue(padding[1] + padding[3] <= 2295)
            assertNull(focus.fitPadding(small, 1080, 2100, downloading))
        }
        assertArrayEquals(intArrayOf(56, 256, 56, 568), this.focus.fitPadding(doubleArrayOf(0.0, 200.0, 0.0, 400.0), 1080, 2400, false))
    }

    @Test fun theExtraRoomBelowAFramedLineSurvivesRotationAndHighDensity() {
        val start = LatLon(-41.0, 175.0)
        val south = focus.fitCentre(start, 14.0, 0.0, 112.0)
        val west = focus.fitCentre(start, 14.0, 90.0, 112.0)
        assertEquals(start.lon, south.lon, 1e-10)
        assertTrue(south.lat < start.lat)
        assertEquals(start.lat, west.lat, 1e-10)
        assertEquals(28.0, (start.lon - west.lon) * 512.0 * 16384 / 360, 1e-6)
        assertTrue(focus.fitCentre(start, 14.0, 180.0, 112.0).lat > start.lat)
        assertTrue(focus.fitCentre(start, 14.0, 270.0, 112.0).lon > start.lon)
    }

    @Test fun outsideTheMainlandDoesNotClampToTheEdge() {
        assertEquals(true, focus.inRegion(first))
        assertEquals(false, focus.inRegion(MapCommand.CenterOn(-43.8, -176.8)))
        assertEquals(false, focus.inRegion(first.copy(south = -52.3)))
        assertNull(focus.inRegion(MapCommand.Rotate(0.0)))
    }

    @Test fun aBendCanExpandTheInitialBoundsOnlyOnce() {
        focus.accept(first)
        focus.accept(MapCommand.Rotate(35.0))
        assertSame(final, focus.accept(update))
        assertNull(focus.accept(update))
        assertSame(final, focus.target)
    }

    @Test fun aPointUnderTheSheetIsOutOfSightAndOneAtTheVeryEdgeIsNot() {
        val pad = doubleArrayOf(0.0, 200.0, 0.0, 600.0)
        fun shown(x: Int, y: Int) = focus.onMap(x.toFloat(), y.toFloat(), 1080, 2400, pad)
        assertTrue(shown(0, 200))
        assertTrue(shown(1080, 1800))
        assertFalse(shown(500, 1801))
        assertFalse(shown(500, 199))
        assertFalse(shown(-1, 900))
        assertFalse(shown(1081, 900))
    }

    @Test fun neverMoveTheMapAfterAGestureOrAReplacement() {
        focus.accept(first)
        focus.target = null
        assertNull(focus.accept(update))
        for (target in listOf(first.copy(), MapCommand.CenterOn(-41.0, 175.3), MapCommand.ZoomBy(-1.0))) {
            focus.accept(target)
            val before = focus.target
            assertNull(focus.accept(update))
            assertSame(before, focus.target)
        }
    }
}
