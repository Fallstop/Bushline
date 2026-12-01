package nz.bushline.app.shell

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.NetworkLeg
import nz.bushline.shared.plan.NetworkPiece
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RunKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LegTextTest {
    private fun at(i: Int) = LatLon(-39.30, 175.50 + i * 0.001)
    private fun leg(vararg pieces: Triple<RunKind, Double, String?>, flags: Int = 0): Leg {
        var i = 0
        return NetworkLeg.of(at(0), at(pieces.size), followed = true, pieces = pieces.map { (k, m, n) ->
            NetworkPiece(k.code, flags, n, m, listOf(at(i), at(++i)))
        })
    }

    @Test fun aLegOverOneKindOfLineNamesItOnce() {
        val l = leg(Triple(RunKind.FOOT_TRACK, 3400.0, "Round the Mountain Track"))
        assertEquals("${nz.bushline.shared.format.Units.distance(l.length)} track (Round the Mountain Track)", LegText.leg(l))
    }

    @Test fun aMixedLegListsWhatItRunsOverLongestFirst() {
        val l = leg(Triple(RunKind.OFF, 140.0, null), Triple(RunKind.FOOT_TRACK, 2200.0, "Round the Mountain Track"),
            Triple(RunKind.ROAD_SEALED, 1100.0, "Ohakune Mountain Road"))
        val total = nz.bushline.shared.format.Units.distance(l.length)
        assertEquals("$total: 2.20 km track (Round the Mountain Track), 1.10 km road (Ohakune Mountain Road), 140 m straight", LegText.leg(l))
    }

    @Test fun aTownLegDoesNotListItsStreets() {
        val l = leg(Triple(RunKind.ROAD_SEALED, 500.0, "Queen Street"), Triple(RunKind.ROAD_SEALED, 400.0, "Karangahape Road"),
            Triple(RunKind.ROAD_SEALED, 300.0, "Symonds Street"), Triple(RunKind.FOOT_TRACK, 200.0, null))
        assertEquals("${nz.bushline.shared.format.Units.distance(l.length)}: 1.20 km road, 200 m track", LegText.leg(l))
        val tracks = leg(Triple(RunKind.FOOT_TRACK, 500.0, "A"), Triple(RunKind.FOOT_TRACK, 400.0, "B"), Triple(RunKind.FOOT_TRACK, 300.0, "C"))
        assertEquals("${nz.bushline.shared.format.Units.distance(tracks.length)} track (A, B and 1 more)", LegText.leg(tracks))
    }

    @Test fun closedAndUnformedStretchesSaySo() {
        val closed = leg(Triple(RunKind.FOOT_TRACK, 900.0, "Kepler Track"), flags = 0b100)
        assertEquals("${nz.bushline.shared.format.Units.distance(closed.length)} closed track (Kepler Track)", LegText.leg(closed))
        val route = leg(Triple(RunKind.ROUTE, 900.0, null))
        assertEquals("${nz.bushline.shared.format.Units.distance(route.length)} route", LegText.leg(route))
    }

    @Test fun legsTheNetworkDidNotRouteKeepTheirOldWording() {
        assertNull(LegText.leg(Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(at(0)), Pt.of(at(1))), listOf("doc:T#0"))))
        assertNull(LegText.share(listOf(Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(at(0)), Pt.of(at(1)))))))
        assertEquals(listOf(LegText.DASHED_LEGS), LegText.notes(listOf(Leg(LegMode.STRAIGHT, listOf(Pt.of(at(0)), Pt.of(at(1))))), straightLegs = true))
        assertEquals(emptyList<String>(), LegText.notes(emptyList(), straightLegs = false))
    }

    @Test fun theSummaryGivesTheTwoLargestShares() {
        val l = leg(Triple(RunKind.FOOT_TRACK, 100.0, null), Triple(RunKind.FOOT_TRACK, 100.0, null), Triple(RunKind.FOOT_TRACK, 100.0, null),
            Triple(RunKind.ROAD_SEALED, 100.0, null), Triple(RunKind.OFF, 100.0, null))
        assertEquals("60% on tracks, 20% on roads", LegText.share(listOf(l)))
        assertEquals("all on roads", LegText.share(listOf(leg(Triple(RunKind.ROAD_SEALED, 100.0, null)))))
        assertNull("nothing on a line", LegText.share(listOf(leg(Triple(RunKind.OFF, 100.0, null)))))
        // An old DOC leg in the same plan counts as track.
        val doc = Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(at(10)), Pt.of(at(11))), listOf("doc:T#0"))
        assertEquals("all on tracks", LegText.share(listOf(doc, leg(Triple(RunKind.FOOT_TRACK, 100.0, null)))))
    }

    @Test fun notesAppearOnlyWhenTheyApply() {
        val plain = leg(Triple(RunKind.FOOT_TRACK, 100.0, null), Triple(RunKind.ROAD_SEALED, 100.0, null))
        assertEquals(emptyList<String>(), LegText.notes(listOf(plain), straightLegs = false))
        val all = listOf(
            leg(Triple(RunKind.OFF, 50.0, null), Triple(RunKind.ROUTE, 100.0, null), Triple(RunKind.VEHICLE_TRACK, 100.0, null)),
            leg(Triple(RunKind.FOOT_TRACK, 100.0, null), flags = 0b100),
        )
        val notes = LegText.notes(all, straightLegs = false)
        assertEquals(4, notes.size)
        assertEquals("Dashed stretches are straight lines, not tracks. Check the ground before you go.", notes[0])
        assertEquals(listOf(LegText.ROUTE, LegText.VEHICLE, LegText.CLOSED), notes.drop(1))
        // A DOC route over a LINZ foot track is unformed too.
        assertEquals(listOf(LegText.ROUTE), LegText.notes(listOf(leg(Triple(RunKind.FOOT_TRACK, 100.0, null), flags = 0b0110_0011)), false))
    }

    private fun straight(from: Int, to: Int) = Leg(LegMode.STRAIGHT, listOf(Pt.of(at(from)), Pt.of(at(to))))

    @Test fun shortJoinsOntoALineSayNothing() {
        // About 86 m each: the stubs that join tapped points to a track.
        val stub = straight(0, 1)
        val doc = Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(at(1)), Pt.of(at(20))), listOf("doc:T#0"))
        val routed = leg(Triple(RunKind.OFF, 100.0, null), Triple(RunKind.FOOT_TRACK, 900.0, null), Triple(RunKind.OFF, 100.0, null))
        assertEquals(0.0, LegText.tracklessMetres(listOf(stub, doc, routed, straight(30, 31))), 1e-9)
        assertNull(LegText.trackless(listOf(stub, doc, routed)))
    }

    @Test fun aLongStraightStretchCountsInFullAndStubsStillDoNot() {
        val long = straight(0, 5)
        assert(long.length > LegText.STUB_METRES)
        val doc = Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(at(5)), Pt.of(at(20))), listOf("doc:T#0"))
        assertEquals(long.length, LegText.tracklessMetres(listOf(long, doc, straight(20, 21))), 1e-6)
        assertEquals("${nz.bushline.shared.format.Units.distance(long.length)} with no track", LegText.trackless(listOf(long, doc)))
    }

    @Test fun straightPiecesThatMeetAreOneStretch() {
        // Two 2-step straight legs, about 170 m each, end to end: one stretch of about 340 m.
        val a = straight(0, 2); val b = straight(2, 4)
        val stretches = LegText.straightStretches(listOf(a, b))
        assertEquals(1, stretches.size)
        assertEquals(a.length + b.length, stretches[0], 1e-6)
        assertEquals(a.length + b.length, LegText.tracklessMetres(listOf(a, b)), 1e-6)
    }

    @Test fun aStraightRunInsideARoutedLegCountsWhenLong() {
        // Ten steps of about 86 m: one on a track, then nine straight, so the straight run is about 770 m.
        val routed = leg(Triple(RunKind.FOOT_TRACK, 100.0, null), *Array(9) { Triple(RunKind.OFF, 100.0, null) })
        // The run's share of the leg's own length: 900 of 1000 run metres.
        assertEquals(routed.length * 0.9, LegText.tracklessMetres(listOf(routed)), 1e-6)
    }

    @Test fun aPageThatSaysHowFarOffTrackLeavesOutTheDashedNote() {
        val straight = Leg(LegMode.STRAIGHT, listOf(Pt.of(at(0)), Pt.of(at(1))))
        assertEquals(emptyList<String>(), LegText.notes(listOf(straight), straightLegs = true, dashed = false))
        val route = leg(Triple(RunKind.ROUTE, 900.0, null), Triple(RunKind.OFF, 100.0, null))
        assertEquals(listOf(LegText.ROUTE), LegText.notes(listOf(route), straightLegs = false, dashed = false))
    }
}
