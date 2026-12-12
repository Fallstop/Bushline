package nz.bushline.app.elevation

import nz.bushline.app.map.ReleaseSources
import nz.bushline.app.panels.ProfileText
import nz.bushline.app.panels.lineReadings
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.elevation.DemAlignment
import nz.bushline.shared.elevation.DemProfileResult
import nz.bushline.shared.elevation.DemProfiles
import nz.bushline.shared.elevation.DemSampler
import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileTextTest {
    private val index = DemFixture.index()
    private fun profile(from: LatLon, to: LatLon, seaX: Int? = null) = (DemProfiles.build(listOf(listOf(from, to)),
        DemSampler(index, DemFixture.tiles(index, seaX)), DemAlignment(SourceKind.MAP_SELECTION, "r1", "x"), PolicyDate(2026, 11, 3)) as DemProfileResult.Ready).profile
    private val lidar = ReleaseSources.cellBounds(10, DemFixture.LIDAR_X, DemFixture.Y)
    private val base = ReleaseSources.cellBounds(10, DemFixture.BASE_X, DemFixture.Y)
    private val mid = (lidar.south + lidar.north) / 2

    @Test fun walkingTimeBelongsToTheContinuousPlanAndNeverToAnImportedItinerary() {
        val a = LatLon(mid, lidar.west + 0.05)
        val b = LatLon(mid, lidar.west + 0.15)
        val state = ProfileState.Ready(profile(a,b), index)
        val leg = Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))
        fun fields(leg: Leg, s: ProfileState = state) = lineReadings(leg.length, listOf(leg), s).map { it.label }
        assertEquals(listOf("distance", "est. walk", "climb", "descent"), fields(leg))
        assertEquals(listOf("distance", "climb", "descent"), fields(leg.copy(mode = LegMode.IMPORTED)))
        assertEquals(listOf("distance"), fields(leg, ProfileState.Loading))
    }

    @Test fun lidarOnlyIsNzvd2016AndSaysNothingUnverified() {
        val t = ProfileText(profile(LatLon(mid, lidar.west + 0.05), LatLon(mid, lidar.west + 0.15)), index)
        assertEquals("Above sea level (NZVD2016)", t.datum())
        assertFalse(t.datumWarn)
        assertNull(t.unverifiedSources())
        assertEquals("LINZ, CC BY 4.0", t.credit())
        assertTrue(t.notes().isEmpty())
        // TalkBack reads the chart as this sentence, so it carries the numbers the chart draws.
        assertTrue(t.description(), Regex("^Terrain profile, .+ metres, climb \\d+ metres, descent \\d+ metres\\. Heights above sea level \\(NZVD2016\\)\\.").containsMatchIn(t.description()))
    }

    @Test fun crossingIntoTheBaseIsMixedAndNamesTheUnverifiedSource() {
        val p = profile(LatLon(mid, lidar.east - 0.05), LatLon(mid, base.west + 0.05))
        val t = ProfileText(p, index)
        assertTrue(t.datumWarn)
        assertTrue(t.datum(), t.datum().startsWith("Above sea level (NZVD2016) for ") && "the survey doesn't say for" in t.datum())
        assertEquals("New Zealand Contour-Interpolated 8m DEM: no vertical datum stated", t.unverifiedSources())
        assertEquals("LINZ, CC BY 4.0", t.credit())
    }

    @Test fun seaIsAGapWithItsLengthAndClimbIsQualified() {
        val p = profile(LatLon(mid, base.west + 0.01), LatLon(mid, base.east - 0.01), seaX = DemFixture.BASE_X)
        val t = ProfileText(p, index)
        assertTrue(t.noDataMetres > 3000)
        assertTrue(t.notes().any { it.startsWith("No heights for ") && it.endsWith("left as a gap.") })
        assertTrue(t.notes().any { it.startsWith("Climb and descent count only the") })
        assertTrue(t.description().contains("the survey doesn't say"))
    }
}
