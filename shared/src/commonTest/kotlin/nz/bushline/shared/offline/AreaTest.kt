package nz.bushline.shared.offline

import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.*
import kotlin.math.abs
import kotlin.test.*

class AreaTest {
    private fun hash(c: Char) = c.toString().repeat(64)

    /** A cellZoom-1 layer: cell (0, 0) is the north-west quarter of the world, (1, 1) the south-east. */
    private fun index(id: String, cells: List<Triple<Int, Int, Char>>, overview: Char? = null): CellIndex {
        val ov = overview?.let { ""","overview":{"sha256":"${hash(it)}","bytes":100,"minzoom":0,"maxzoom":0}""" } ?: ""
        val layer = Layer.parse("""{"tilejson":"3.0.0","name":"$id","tiles":["/v1/r/r1/t/$id/{z}/{x}/{y}"],"minzoom":${if (overview != null) 0 else 1},"maxzoom":4,
            "bounds":[-180,-85,180,85],"attribution":"x","bushline":{"kind":"raster","format":"avif","tileCompression":"none","tileSize":512,
            "cellZoom":1$ov,"cells":{"url":"/v1/r/r1/layers/$id/cells.json","sha256":"${hash('f')}","bytes":1,"count":${cells.size}},
            "sources":[{"id":"s1","title":"Survey one","licensors":[],"producers":[],"licence":"CC-BY-4.0","licenceUrl":"https://x",
            "captureStart":"2024-12-06","captureEnd":"2025-03-27","resolutionMetres":0.25},
            {"id":"s2","title":"Survey two","licensors":[],"producers":[],"licence":"CC-BY-4.0","licenceUrl":"https://x","resolutionMetres":0.075}]}}""".encodeToByteArray(), "r1", id)
        val list = cells.map { (x, y, c) -> Cell(x, y, Archive(Blob(hash(c), 1000L * (c - 'a' + 1)), 1, 4), listOf(if (x == 0) "s1" else "s2")) }
        return CellIndex(layer, list)
    }

    private val box = AreaPlanner.bounds(Bounds(-90.0, -40.0, 90.0, 40.0))

    @Test fun boundaryArchivesAreSharedWithoutCountingAnotherSurvey() {
        val layers = listOf(
            index("aerial", listOf(Triple(0, 0, 'a'), Triple(1, 0, 'b')), '9'),
            index("elevation", listOf(Triple(0, 0, 'a'), Triple(1, 0, 'c'))),
        )
        val ring = AreaPlanner.bounds(Bounds(-45.0, 5.0, 0.0, 45.0))
        val installed = setOf(hash('a'))
        val previous = installed + hash('d')
        val prepared = AreaQuotes.prepare(layers, ring, installed)
        for (layer in prepared.layers) {
            assertEquals(1, layer.cells)
            assertEquals(listOf("s1"), layer.sources.map { it.id })
            assertEquals(1.0, layer.coverage, 1e-10)
        }
        for (ids in listOf(setOf("aerial"), setOf("elevation"), setOf("aerial", "elevation"))) {
            val direct = AreaPlanner.plan(layers.filter { it.layer.id in ids }, ring, AreaQuotes.ALL_ZOOMS, installed, previous)
            val chosen = prepared.select(ids, previous).plan
            assertEquals(direct, chosen)
            assertEquals(setOf(hash('d')), assertNotNull(chosen).removedHashes)
        }
        assertNull(prepared.select(emptySet()).plan)
    }

    @Test fun quoteCountsCoverageBytesDedupeAndSources() {
        val aerial = index("aerial", listOf(Triple(0, 0, 'a'), Triple(1, 1, 'b')))
        val topo = index("topo50", listOf(Triple(0, 0, 'c'), Triple(0, 1, 'd'), Triple(1, 0, 'e'), Triple(1, 1, 'a')), overview = '9')
        val q = AreaQuotes.quote(listOf(aerial, topo), box, setOf("aerial", "topo50"), installed = setOf(hash('c')))
        val a = q.layer("aerial")!!
        assertEquals(2, a.cells)
        assertTrue(abs(a.coverage - 0.5) < 1e-9, "two of four equal quarters: ${a.coverage}")
        assertEquals(3000, a.bytes)
        assertEquals(listOf("s1", "s2"), a.sources.map { it.id })
        val t = q.layer("topo50")!!
        assertEquals(4, t.cells); assertTrue(abs(t.coverage - 1) < 1e-9)
        assertEquals(100 + 3000 + 4000 + 5000 + 1000, t.bytes)
        assertEquals(t.bytes - 3000, t.downloadBytes)
        // 'a' is in both layers and counted once; 'c' is already installed.
        assertEquals(3000 + 100 + 3000 + 4000 + 5000, q.plan!!.totalBytes)
        assertEquals(q.plan!!.totalBytes - 3000, q.plan!!.downloadBytes)
        assertNull(AreaQuotes.quote(listOf(aerial), box, emptySet()).plan)
        assertEquals("0.075 to 0.25 m", AreaQuotes.resolution(a.sources))
        assertEquals("2024 to 2025", AreaQuotes.years(a.sources))
        assertEquals("10 m", AreaQuotes.resolution(listOf(SourceInfo("x", "", 10.0, null, null))))
    }

    @Test fun ringSizeAndOutline() {
        val ring = AreaPlanner.bounds(Bounds(173.0, -41.0, 173.1, -40.9))
        val s = AreaGeometry.size(ring)
        assertTrue(abs(s.widthKm - 8.41) < 0.05, "width ${s.widthKm}")
        assertTrue(abs(s.heightKm - 11.12) < 0.05, "height ${s.heightKm}")
        assertTrue(abs(s.areaKm2 - s.widthKm * s.heightKm) / s.areaKm2 < 0.01, "area ${s.areaKm2}")
        assertEquals("8.4 × 11 km", AreaGeometry.label(s))
        assertTrue(AreaGeometry.contains(ring, LatLon(-40.95, 173.05)))
        assertFalse(AreaGeometry.contains(ring, LatLon(-40.95, 173.2)))
        assertTrue(AreaGeometry.outlineFeature(ring, "a1").contains("[173.0,-41.0]]"))
    }

    @Test fun namesComeFromTracksThenTopo50Sheets() {
        assertEquals("BQ31", AreaNames.sheetCode(LatLon(-41.2865, 174.7762)))
        assertEquals("BN25", AreaNames.sheetCode(LatLon(-40.82, 172.98)))
        assertNull(AreaNames.sheetCode(LatLon(10.0, 10.0)))
        val sheets = mapOf("BN25" to "NZ Topo50 BN25 - Tōtaranui", "BP26ptBP27" to "NZ Topo50 BP26ptBP27 - Nelson")
        val ring = AreaPlanner.bounds(Bounds(172.95, -40.85, 173.0, -40.8))
        assertEquals("Tōtaranui", AreaNames.suggest(ring, sheets))
        assertEquals("Tōtaranui 2", AreaNames.suggest(ring, sheets, taken = setOf("Tōtaranui")))
        val inside = DocTrack("t", "f", "Abel Tasman Coast Track", listOf(listOf(LatLon(-40.82, 172.97), LatLon(-40.83, 172.98))), emptyMap(), null, false)
        val outside = DocTrack("u", "g", "Elsewhere", listOf(listOf(LatLon(-41.5, 172.0))), emptyMap(), null, false)
        assertEquals("Abel Tasman Coast Track", AreaNames.suggest(ring, sheets, listOf(outside, inside)))
        assertTrue(AreaNames.suggest(AreaPlanner.bounds(Bounds(170.0, -30.0, 170.1, -29.9)), sheets).startsWith("Area at "))
    }
}
