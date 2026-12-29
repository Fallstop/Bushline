package nz.bushline.app

import nz.bushline.app.map.TestRelease
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.StatusAction
import nz.bushline.app.shell.StatusLine
import nz.bushline.app.shell.StatusText
import nz.bushline.app.shell.spokenBearing
import nz.bushline.app.shell.Credit
import nz.bushline.app.tileapi.NetStatus
import nz.bushline.app.topo.TopoDetail
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.LocationSourceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusTextTest {
    @Test fun visibleGapsOfferAUsefulActionForTheCurrentConnection() {
        fun status(detail: TopoDetail, online: Boolean = false, locate: Boolean = false) =
            StatusText.line(locate, LiveUi(net = NetStatus(online = online)), true, false, detail)
        for (detail in listOf(TopoDetail.Partial, TopoDetail.Missing)) {
            assertEquals(StatusAction.Wider, status(detail)?.action)
            assertEquals(StatusAction.Retry, status(detail, online = true)?.action)
            assertEquals(StatusAction.AllowLocation, status(detail, locate = true)?.action)
        }
        fun osm(detail: TopoDetail, online: Boolean) = StatusText.line(false, LiveUi(net = NetStatus(online = online)), true, false, detail, "OSM")
        assertEquals(StatusLine("Offline · No OSM detail here", StatusAction.Wider), osm(TopoDetail.Missing, online = false))
        assertEquals(StatusLine("Some OSM missing", StatusAction.Retry, alert = true), osm(TopoDetail.Partial, online = true))
        assertNull(status(TopoDetail.Reduced)?.action)
        assertEquals(StatusAction.OfflineMaps, status(TopoDetail.Normal)?.action)
        assertNull(status(TopoDetail.Normal, online = true))
        assertEquals(10.7, StatusText.widerZoom(15.0), 0.0)
        assertEquals(8.3, StatusText.widerZoom(10.7), 0.0)
        assertEquals(5.0, StatusText.widerZoom(8.3), 0.0)
    }

    private val precise = LiveLocation(access = LocationAccess.PRECISE, source = LocationSourceState.REQUESTING, demands = setOf(LocationDemand.MAP))

    @Test fun limitedDetailHasOneCompactActionAndNoWarningBeforeTheLocalCheck() {
        val blank = LiveUi(net = NetStatus(online = false))
        assertNull(StatusText.overview(blank, 4.5))
        val country = blank.copy(overviewOnly = true)
        assertEquals(StatusAction.InternetSettings, StatusText.overview(country, 4.5)!!.action)
        assertEquals(StatusAction.ShowNZ, StatusText.overview(country, 10.0)!!.action)
        assertEquals(StatusAction.Retry, StatusText.overview(country.copy(net = NetStatus(online = true, serverDown = true)), 5.0)!!.action)
    }

    @Test fun noMapSaysWhyAndWhatToDo() {
        assertEquals("You're offline", StatusText.noMap(true, NetStatus(online = false)).title)
        assertEquals(StatusAction.InternetSettings, StatusText.noMap(true, NetStatus(online = false)).action)
        val down = StatusText.noMap(true, NetStatus(online = true, serverDown = true))
        assertEquals("Can't reach the map server", down.title)
        assertEquals(StatusAction.Retry, down.action)
        assertTrue(StatusText.noMap(true, NetStatus(checking = true)).busy)
        assertNull(StatusText.noMap(false, NetStatus(online = false)).action)
        assertEquals("Couldn't store the map", StatusText.noMap(true, NetStatus(unreadable = true)).title)
    }

    @Test fun networkLinesOnlyOverAMap() {
        val offline = LiveUi(net = NetStatus(online = false))
        assertNull(StatusText.line(locate = false, offline, hasMap = false, slowFix = false))
        val line = StatusText.line(locate = false, offline.copy(release = TestRelease.of()), hasMap = true, slowFix = false)!!
        assertEquals(StatusAction.OfflineMaps, line.action)
        assertTrue(line.text.startsWith("Offline ·"))
        assertNull(StatusText.line(false, LiveUi(), hasMap = true, slowFix = false))
    }

    @Test fun locationLinesOnlyOnceTheUserAsked() {
        val approx = LiveUi(location = precise.copy(access = LocationAccess.APPROXIMATE))
        assertNull(StatusText.line(locate = false, approx, hasMap = true, slowFix = false))
        assertEquals(StatusAction.AllowPrecise, StatusText.line(true, approx, true, false)!!.action)
        assertEquals(StatusAction.AppSettings, StatusText.line(true, approx.copy(locationBlocked = true), true, false)!!.action)
        assertEquals(StatusAction.AllowLocation, StatusText.line(true, LiveUi(location = precise.copy(access = LocationAccess.NONE)), true, false)!!.action)
        val off = LiveUi(location = precise.copy(source = LocationSourceState.PROVIDER_DISABLED))
        assertEquals(StatusAction.LocationSettings, StatusText.line(true, off, true, false)!!.action)
    }

    @Test fun waitingForAFixExplainsItselfAfterAWhile() {
        val waiting = LiveUi(location = precise)
        assertEquals("Finding your position…", StatusText.line(true, waiting, true, slowFix = false)!!.text)
        assertTrue(StatusText.line(true, waiting, true, slowFix = true)!!.text.contains("open sky"))
        // Position problems outrank the network: the user just asked to see where they are.
        val both = waiting.copy(net = NetStatus(online = false), release = TestRelease.of())
        assertEquals("Finding your position…", StatusText.line(true, both, true, false)!!.text)
    }

    @Test fun speechUsesWordsNotSymbols() {
        assertEquals("23 degrees, north-east", spokenBearing(23.4))
        assertEquals("0 degrees, north", spokenBearing(359.8))
    }

    @Test fun theMapCreditIsShortAndNeverCutOff() {
        assertEquals("© LINZ, OpenStreetMap", Credit.line(listOf("LINZ", "OpenStreetMap")))
        assertEquals("© LINZ, OpenStreetMap, DOC and 35 more", Credit.line(listOf("LINZ", "OpenStreetMap", "DOC") + (1..35).map { "Council $it" }))
        assertEquals("Map data", Credit.line(emptyList()))
    }

    @Test fun welcomeLeavesTheMapVisibleAndDismissesToHome() {
        val s = ShellState().open(Route.Welcome)
        assertEquals(Detent.Peek, s.detent)
        assertEquals(listOf(Route.Home), s.home().stack)
    }
}
