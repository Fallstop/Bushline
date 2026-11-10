package nz.bushline.app

import nz.bushline.app.map.TestRelease
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.StatusAction
import nz.bushline.app.shell.StatusText
import nz.bushline.app.shell.spokenBearing
import nz.bushline.app.shell.Credit
import nz.bushline.app.tileapi.NetStatus
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.LocationSourceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusTextTest {
    private val precise = LiveLocation(access = LocationAccess.PRECISE, source = LocationSourceState.REQUESTING, demands = setOf(LocationDemand.MAP))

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

    @Test fun welcomeOpensFullAndLeavesForGood() {
        val s = ShellState().open(Route.Welcome)
        assertEquals(Detent.Full, s.detent)
        assertEquals(listOf(Route.Home), s.home().stack)
    }
}
