package nz.bushline.app.shell

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Snappable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanPlaceTest {
    private val track = Snappable("doc:T#0", "Track", listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.01)))
    private val near = { _: LatLon, _: Double -> listOf(track) }
    private val following = PlanDraft()

    @Test fun aHutOffTheTrackPlacesItsPointOnTheTrack() {
        val hut = LatLon(-41.0005, 173.005)   // about 55 m south of the track
        val placed = PlanMath.place(LatLon(-41.0006, 173.0051), following, near, hut)
        assertTrue("placed $placed", Geodesy.distance(placed, LatLon(-41.0, 173.005)) < 1.0)
    }

    @Test fun aHutBeyondTheRadiusOrWithFollowingOffStaysOnTheHut() {
        val far = LatLon(-41.0012, 173.005)   // about 133 m off
        assertEquals(far, PlanMath.place(far, following, near, far))
        val hut = LatLon(-41.0005, 173.005)
        assertEquals(hut, PlanMath.place(hut, following.copy(follow = false), near, hut))
    }

    @Test fun aPlainTapSnapsOnlyWithinTheUsualDistance() {
        val tap = LatLon(-41.0005, 173.005)
        assertEquals(tap, PlanMath.place(tap, following, near))
    }

    @Test fun overTheNetworkAHutSnapsFurtherThanATap() {
        val asked = mutableListOf<Pair<LatLon, Double>>()
        val snap = { p: LatLon, within: Double -> asked += p to within; LatLon(p.lat + 0.0001, p.lon) }
        val hut = LatLon(-41.0005, 173.005)
        val tap = LatLon(-41.0006, 173.0051)
        assertEquals(LatLon(hut.lat + 0.0001, hut.lon), PlanMath.placeOnNetwork(tap, hut, snap))
        assertEquals(LatLon(tap.lat + 0.0001, tap.lon), PlanMath.placeOnNetwork(tap, null, snap))
        assertEquals(listOf(hut to PlanMath.HUT_SNAP_METRES, tap to nz.bushline.shared.plan.RoutePlanner.SNAP_METRES), asked)
    }
}
