package nz.bushline.shared.plan

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import kotlin.test.*

class CoordinateInputTest {
    private val p = LatLon(-41.29, 174.78)

    @Test fun mainlandGridIsOmittedForLocationsWithOtherGrids() {
        val share = Exchange.placeText("Waitangi", LatLon(-43.96, -176.56))
        assertTrue("-43.960000, -176.560000" in share)
        assertFalse("NZTM" in share)
        assertTrue("NZTM" in Exchange.placeText("Wellington", p))
    }

    @Test fun mapGridLabelsAreCheckedAndBothOrdersWork() {
        val grid = Nztm.forward(p)
        val e = grid.easting.toInt()
        val n = grid.northing.toInt()
        for (text in listOf("NZTM E $e N $n", "$e $n", "$n $e", "NZTM2000 $n" + "N, " + e + "E", "N$n E$e")) {
            assertTrue(Geodesy.distance(p, assertNotNull(Exchange.parse(text), text)) < 2.0)
        }
        for (text in listOf("E $n N $e", "E $e E $n", "-$e $n", "Town 12 Road 42", "1 2 3", "12 km 40 m")) {
            assertNull(Exchange.parse(text), text)
        }
    }

    @Test fun degreesMinutesSecondsAndMapLinks() {
        for (text in listOf(
            "-41.29, 174.78", "−41.29 174.78", "174.78,-41.29", "41.29° S 174.78° E", "S41.29 E174.78",
            "41°17.4′S 174°46.8′E", "41°17′24″ S, 174°46′48″ E", "E174 46 48 S41 17 24",
            "-41°17'24\",174°46'48\"", "geo:-41.29,174.78", "geo:0,0?q=-41.29,174.78(Hut)",
            "https://www.openstreetmap.org/?mlat=-41.29&mlon=174.78#map=15/-41.2/174.7",
            "https://maps.google.com/?q=-41.29%2C174.78", "https://www.google.com/maps/@-41.29,174.78,13z",
        )) {
            assertTrue(Geodesy.distance(p, assertNotNull(Exchange.parse(text), text)) < .001, text)
        }
    }

    @Test fun invalidMinutesAxesAndAmbiguousLabelsAreNotCoerced() {
        for (text in listOf("-41N 174E", "+41 S 174 E", "41N 45N", "41°60′S 174E", "41°0′60″S 174E",
            "41°2′S 180°1′E", "geo:0,0", "go to 41 170", "https://example.org/path/41/170", "S1.2 3 E174.0",
            "W181 N0", "41.29 E", "12 34 56", "0.0,-0.0", "1".repeat(3000))) {
            assertNull(Exchange.parse(text), text.take(72))
        }
    }
}
