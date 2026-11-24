package nz.bushline.shared.plan

import nz.bushline.shared.geo.LatLon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RunsTest {
    private val a = LatLon(-39.30, 175.50); private val b = LatLon(-39.30, 175.51)
    private val c = LatLon(-39.31, 175.51); private val d = LatLon(-39.31, 175.52); private val e = LatLon(-39.311, 175.521)

    private fun piece(kind: RunKind, from: LatLon, to: LatLon, name: String? = null, flags: Int = 0) =
        NetworkPiece(kind.code, flags, name, nz.bushline.shared.geo.Geodesy.distance(from, to), listOf(from, to))

    /** Track, road, closed track, then off the network to a hut. */
    private val leg = NetworkLeg.of(a, e, followed = true, pieces = listOf(
        piece(RunKind.FOOT_TRACK, a, b, "Round the Mountain Track", 0b0100_0011),
        piece(RunKind.ROAD_SEALED, b, c, "Ohakune Mountain Road"),
        piece(RunKind.FOOT_TRACK, c, d, "Old Track", 0b101),
        piece(RunKind.OFF, d, e),
    ))

    @Test fun groundSortsKindsAsATramperWould() {
        fun g(kind: RunKind, doc: Int = 0) = LegRun(0, kind.code, 1.0, doc = doc).ground
        assertEquals(Ground.TRACK, g(RunKind.FOOT_TRACK))
        assertEquals(Ground.TRACK, g(RunKind.CYCLE_TRACK))
        assertEquals(Ground.ROUTE, g(RunKind.FOOT_TRACK, doc = 3), "DOC's route category wins on a foot track")
        assertEquals(Ground.ROAD, g(RunKind.ROAD_METALLED, doc = 3), "but not on a road")
        assertEquals(Ground.ROUTE, g(RunKind.ROUTE))
        assertEquals(Ground.VEHICLE_TRACK, g(RunKind.VEHICLE_TRACK))
        assertEquals(Ground.ROAD, g(RunKind.ROAD_UNMETALLED))
        assertEquals(Ground.HIGHWAY, g(RunKind.HIGHWAY))
        assertEquals(Ground.OFF, g(RunKind.OFF))
        assertEquals(Ground.OTHER, LegRun(0, 42, 1.0).ground, "a kind added later")
    }

    @Test fun strokesJoinRunsDrawnAlikeAndKeepTheLineWhole() {
        val s = leg.strokes()
        assertEquals(listOf(false to false, false to true, true to false), s.map { it.straight to it.closed })
        assertEquals(listOf(listOf(a, b, c), listOf(c, d), listOf(d, e)), s.map { st -> st.points.map { it.latLon } })
        // Without runs a leg is one stroke, dashed only when straight.
        val straight = Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))
        assertEquals(listOf(LegStroke(true, false, straight.points)), straight.strokes())
        val doc = Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(a), Pt.of(b)), listOf("doc:T#0"))
        assertEquals(listOf(LegStroke(false, false, doc.points)), doc.strokes())
    }

    @Test fun aStrokeOfOneStretchOffTheNetworkIsStillDrawn() {
        val off = NetworkLeg.of(a, c, followed = true, pieces = listOf(piece(RunKind.OFF, a, b), piece(RunKind.FOOT_TRACK, b, c)))
        assertEquals(listOf(listOf(a, b), listOf(b, c)), off.strokes().map { st -> st.points.map { it.latLon } })
        assertEquals(listOf(true, false), off.strokes().map { it.straight })
    }

    @Test fun followedMetresLeaveOutTheStretchOffTheNetwork() {
        val offShare = leg.runs.last().metres / leg.runs.sumOf { it.metres }
        assertEquals(leg.length * (1 - offShare), leg.followedMetres, 1e-6)
        val straight = Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))
        val doc = Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(b), Pt.of(c)), listOf("doc:T#0"))
        assertEquals(0.0, straight.followedMetres)
        assertEquals(doc.length, doc.followedMetres)
        val route = SavedRoute("r", "R", listOf(Pt.of(a), Pt.of(e)), listOf(leg), 0, 0)
        assertEquals(1 - offShare, route.followedShare, 1e-9)
    }

    @Test fun sharesGroupByGroundAndClosureWithNamesLongestFirst() {
        val twoTracks = NetworkLeg.of(a, d, followed = true, pieces = listOf(
            piece(RunKind.FOOT_TRACK, a, b, "Short"), piece(RunKind.FOOT_TRACK, b, d, "Long"), piece(RunKind.ROAD_SEALED, d, e),
        ))
        val shares = groundShares(listOf(twoTracks))
        assertEquals(listOf(Ground.TRACK, Ground.ROAD), shares.map { it.ground })
        assertEquals(listOf("Long", "Short"), shares[0].names)
        assertEquals(emptyList<String>(), shares[1].names)
        assertEquals(listOf(Ground.ROAD to false, Ground.TRACK to false, Ground.TRACK to true, Ground.OFF to false).sortedBy { it.toString() },
            groundShares(listOf(leg)).map { it.ground to it.closed }.sortedBy { it.toString() })
    }

    @Test fun planMetresCountOldLegsByWhatTheyWere() {
        val straight = Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))
        val doc = Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(b), Pt.of(c)), listOf("doc:T#0"))
        val imported = Leg(LegMode.IMPORTED, listOf(Pt.of(c), Pt.of(d)))
        val m = groundMetres(listOf(straight, doc, imported, leg))
        assertEquals(setOf(Ground.OFF, Ground.TRACK, Ground.ROAD), m.keys)
        val legTotal = leg.runs.sumOf { it.metres }
        assertEquals(doc.length + leg.length * (leg.runs[0].metres + leg.runs[2].metres) / legTotal, m.getValue(Ground.TRACK), 1e-6)
        assertTrue(m.getValue(Ground.OFF) > straight.length, "the hut's stretch is off the network too")
    }

    @Test fun runsThatDoNotFitThePointsAreDrawnAsOneLine() {
        val pts = listOf(Pt(-39.30, 175.50), Pt(-39.30, 175.51), Pt(-39.31, 175.51))
        fun leg(vararg starts: Int, points: List<Pt> = pts) = Leg(LegMode.FOLLOWS_LINE, points, runs = starts.map { LegRun(it, RunKind.FOOT_TRACK.code, 100.0) })
        // Out of order, past the end, before the start, and runs with nothing to run over.
        for (bad in listOf(leg(1, 0), leg(0, 2), leg(-1, 1), leg(0, 5), leg(0, points = emptyList()), leg(0, points = pts.take(1)))) {
            assertEquals(listOf(null to bad.points), bad.runLines())
            assertEquals(listOf(LegStroke(false, false, bad.points)), bad.strokes())
        }
        assertEquals(2, leg(0, 1).runLines().size)
    }
}
