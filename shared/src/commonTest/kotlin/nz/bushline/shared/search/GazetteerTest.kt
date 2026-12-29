package nz.bushline.shared.search

import nz.bushline.shared.geo.LatLon
import kotlin.test.*

class GazetteerTest {
    private fun place(name: String, lat: Double, alt: String = "[]") =
        """{"type":"Feature","geometry":{"coordinates":[175.000001,$lat],"type":"Point"},"properties":{"name":"$name","official":true,"geom":"point","type":"Town","alt":$alt}}"""
    private val data = listOf(
        place("Taupō Bay", -40.0), place("Lake Taupō", -41.0), place("Taupō", -39.123456),
        place("Whanganui", -39.9, """[{"name":"Port Wanganui"},{"name":"Wanganui","status":"Replaced"}]"""),
        place("Waikanae", -40.0), place("Waikanae", -42.0),
    )
    private fun build(rows: List<String> = data, count: Int = rows.size) =
        Gazetteer.build("""{"features":[${rows.joinToString(",")}],"type":"FeatureCollection"}""".encodeToByteArray(), count)
    private val here = LatLon(-40.0, 175.0)

    @Test fun nearbyIsLimitedSortedAndWrapsLongitude() {
        val names = build()
        val hits = names.nearby(here, 15_000.0)
        assertEquals(listOf("Taupō Bay", "Waikanae", "Whanganui"), hits.map { it.place.name })
        assertEquals(hits.take(2), names.nearby(here, 15_000.0, 2))
        assertTrue(names.nearby(here, 0.0).isEmpty())
        val edge = build(listOf(place("Island", -40.0).replace("175.000001", "-179.999")))
        assertEquals("Island", edge.nearby(LatLon(-40.0, 179.999), 200.0).single().place.name)
        assertTrue(edge.nearby(LatLon(-40.0, 179.999), 140.0).isEmpty())
    }

    @Test fun nearbyMatchesExhaustiveSphericalDistances() {
        val random = kotlin.random.Random(462)
        val coords = List(500) { LatLon(random.nextDouble(-89.0,89.0),random.nextDouble(-180.0,180.0)) }
        val spots = build(coords.mapIndexed { i, p -> place("P$i", p.lat).replace("175.000001",p.lon.toString()) })
        for (centre in coords.take(40) + LatLon(-90.0,179.99)) {
            val expected = coords.mapIndexed { i, p -> "P$i" to nz.bushline.shared.geo.Geodesy.distance(centre,p) }
                .filter { it.second < 2_500_000.0 }.sortedBy { it.second }.take(7).map { it.first }
            assertEquals(expected, spots.nearby(centre, 2_500_000.0,7).map { it.place.name })
        }
    }

    @Test fun foldsMacronsApostrophesAndSeparatorsAndKeepsThePublishedName() {
        val index = build()
        for (word in listOf("TAUPO", "Taupō", "taupo\u0304", "  taupo ")) {
            assertEquals(listOf("Taupō", "Taupō Bay", "Lake Taupō"), index.search(word, here).map { it.place.name })
        }
        val point = index.search("taupo", here, 1).single().place
        assertEquals(LatLon(-39.123456, 175.000001), point.at)
        assertTrue(point.official)
        assertEquals("maoris pass", searchKey("Māori’s  / Pass"))
        assertTrue(index.search(" -- ", here).isEmpty())
        assertTrue(index.search("bay lake", here).isEmpty())
    }

    @Test fun shortAndLongFormsOfAWordFindTheSameNamesAsTheyAreTyped() {
        val index = build(listOf(place("Mount Tasman", -40.1), place("Mt Alford Scenic Reserve", -40.2), place("Mountain House", -40.3),
            place("Saint Bathans", -40.4), place("St. Arnaud", -40.5), place("Stewart Island", -40.6), place("Ward St", -40.7)))
        fun names(query: String) = index.search(query, here).map { it.place.name }
        assertEquals(-1, index.search("Mt. Tasman", here).single().rank)
        for ((short, long) in listOf("Mt Tasman" to "Mount Tasman", "Mt Alford" to "Mount Alford", "St Bathans" to "Saint Bathans",
            "St. Arnaud" to "Saint Arnaud")) {
            assertEquals(index.search(long, here), index.search(short, here))
            for (query in listOf(short, long)) for (n in 1..query.length) {
                assertTrue(names(query.take(n)).any { searchKey(it).startsWith(searchKey(long)) }, query.take(n))
            }
        }
        assertEquals(listOf("Mount Tasman", "Mt Alford Scenic Reserve", "Mountain House"), names("mt"))
        assertEquals(listOf("Saint Bathans", "St. Arnaud", "Stewart Island", "Ward St"), names("St "))
        assertEquals(listOf("Ward St"), names("ward st"))
    }

    @Test fun oneKeyForEveryWayAWordIsPrinted() {
        for (names in listOf(listOf("Mt Tasman", "Mt. Tasman", "MOUNT TASMAN"), listOf("Burnett Mts Easement", "Burnett Mountains Easement"),
            listOf("Hollyford Tk - Hidden Falls", "Hollyford Track/Hidden Falls"), listOf("Loop/Nature Tks", "Loop/Nature Tracks"),
            listOf("Dunlop Stm", "Dunlop Stream"), listOf("St James W/Way", "Saint James W/Way"), listOf("Mt St Mary", "Mount Saint Mary"),
            listOf("Back Ridge Biv", "Back Ridge Bivvy", "Back Ridge Bivy", "Back Ridge Bivouac"))) {
            assertEquals(1, names.map(::searchKey).distinct().size, names.first())
        }
        for (plain in listOf("mtb track", "mountain house", "stewart island", "scarborough st", "tkb", "stmt")) assertEquals(plain, searchKey(plain))
    }

    @Test fun aliasIsShownOnlyWhenItHelpedAndEachFeatureOccursOnce() {
        val index = build()
        val match = index.search("wanganui", here).single()
        assertEquals("Whanganui", match.place.name)
        assertEquals("Wanganui", match.place.matchedAlias)
        assertEquals(1, match.rank)
        assertNull(index.search("Whang", here).single().place.matchedAlias)
        assertEquals("Port Wanganui", index.search("port", here).single().place.matchedAlias)
        assertEquals(-40.0, index.search("waikanae", here, 1).single().place.at.lat)
        assertEquals(-42.0, index.search("Waikanae", LatLon(-42.4, 175.0), 1).single().place.at.lat)
    }

    @Test fun packedColumnsRoundTripAndRejectBadOffsets() {
        val a = build()
        val ints = mutableListOf<Int>()
        val strings = mutableListOf<String>()
        a.write(ints::add, strings::add)
        fun read() = Gazetteer.read(ints.iterator()::next, strings.iterator()::next)
        val b = read()
        assertEquals(a.size, b.size)
        for (q in listOf("a", "wa", "Port", "taupo", "Waikanae", "empty")) assertEquals(a.search(q, here), b.search(q, here))
        ints[3] = Int.MAX_VALUE
        assertFails { read() }
    }

    @Test fun aTownTakesPriorityOverARemoteNamesakeExceptWhenThatFeatureIsLocal() {
        val index = build(listOf(place("Taupō", -41.0).replace("Town", "Historic Site"), place("Taupō", -38.6)))
        assertEquals("Town", index.search("taupo", here, 1).single().place.kind)
        assertEquals("Historic Site", index.search("taupo", LatLon(-41.04, 175.0), 1).single().place.kind)
    }

    @Test fun partialMalformedOrWrongDataCannotReplaceAGoodIndex() {
        assertFails { build(data, data.size + 1) }
        assertFails { build(data, data.size - 1) }
        assertFails { build(listOf(place("Test", 97.0))) }
        assertFails { build(listOf(place("Test", -37.0).replace("Point", "LineString"))) }
        assertFails { build(listOf(place("", -37.0))) }
        assertFails { build(listOf(place("Test", -37.0).dropLast(8))) }
    }
}
