package nz.bushline.shared

import nz.bushline.shared.format.Units
import nz.bushline.shared.map.ScaleRuler
import nz.bushline.shared.route.ElevationProfile
import nz.bushline.shared.route.ProfileSample
import nz.bushline.shared.geo.LatLon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FormatAndRulerTest {
    @Test fun smallAreasAreNotRoundedUpToASquareKilometre() {
        assertEquals("1,250 m²", Units.area(0.00125))
        assertEquals("1.0 ha", Units.area(0.01))
        assertEquals("14.8 ha", Units.area(0.148))
        assertEquals("1.0 km²", Units.area(1.0))
        assertEquals("2.2 km²", Units.area(2.22))
        assertEquals("1,266 km²", Units.area(1266.15))
    }

    @Test fun distancesSwitchUnitsAndPrecision() {
        assertEquals("480 m", Units.distance(480.4))
        assertEquals("1.24 km", Units.distance(1238.0))
        assertEquals("19.4 km", Units.distance(19_400.0))
    }

    @Test fun gridAndDegreesMatchTopoConventions() {
        assertEquals("1 829 814", Units.grid(1829813.514))
        assertEquals("042°", Units.degrees(42.4))
        assertEquals("000°", Units.degrees(359.6))
        assertEquals("825.6 kB", Units.bytes(825_559))
        assertEquals("8.7 MB", Units.bytes(8_736_681))
        assertEquals("-12.50", Units.fixed(-12.5, 2))
        assertEquals("1,886", Units.number(1886.0))
    }

    @Test fun rulerPicksTheFirstStepAtLeastMinSpacingApart() {
        // 10 m/px: 500 m is 50 px (too tight), 1 km is 100 px.
        assertEquals(1000, ScaleRuler.majorStep(10.0, 52.0))
        assertEquals(listOf("0", "250 m", "500 m", "750 m", "1 km", "1.25 km", "1.5 km", "2.5 km", "12.5 km"),
            listOf(0.0, 250.0, 500.0, 750.0, 1000.0, 1250.0, 1500.0, 2500.0, 12_500.0).map(Units::rulerLabel))
        val ticks = ScaleRuler.ticks(10.0, 260.0)
        assertEquals(listOf("0", "1 km", "2 km"), ticks.filter { it.major }.map { it.label })
        assertEquals(20.0, ticks[1].offset, 1e-9)
        assertTrue(ticks.all { it.offset <= 260.0 })
    }

    @Test fun profileIgnoresNoiseBelowHysteresis() {
        val pts = listOf(100.0, 102.0, 99.0, 120.0, 118.0, 90.0).mapIndexed { i, e -> LatLon(-41.0 + i * 0.001, 173.0, e) }
        val p = ElevationProfile.from(pts)!!
        assertEquals(20.0, p.ascent, 1e-9)
        assertEquals(30.0, p.descent, 1e-9)
        assertEquals(3, p.downsample(3).size)
        assertEquals(p.samples.last(), p.downsample(3).last())
    }

    @Test fun downsampleRetainsEndpointsWhenStrideRoundsDown() {
        val samples = List(242) { ProfileSample(it.toDouble(), 100.0 + it) }
        val result = ElevationProfile(samples, 241.0, 0.0).downsample(240)
        assertEquals(240, result.size)
        assertEquals(samples.first(), result.first())
        assertEquals(samples.last(), result.last())
        assertTrue(result.zipWithNext().all { (a, b) -> a.distance < b.distance })
    }

    @Test fun profileRefusesPartialElevation() {
        assertNull(ElevationProfile.from(listOf(LatLon(-41.0, 173.0, 5.0), LatLon(-41.001, 173.0))))
    }
}
