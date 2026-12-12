package nz.bushline.shared.tileapi

import kotlin.test.*

class LayerTest {
    private val hash = "a".repeat(64)
    private val text = """{"tilejson":"3.0.0","name":"Test","tiles":["/v1/r/r1/t/aerial/{z}/{x}/{y}"],"minzoom":0,"maxzoom":2,"bounds":[166,-48,179,-34],"attribution":"Test","bushline":{"kind":"raster","format":"avif","tileCompression":"none","tileSize":512,"cellZoom":1,"overview":{"sha256":"$hash","bytes":100,"minzoom":0,"maxzoom":0},"cells":{"url":"/v1/r/r1/layers/aerial/cells.json","sha256":"$hash","bytes":200,"count":1},"sources":[]}}"""
    private val cell = """{"x":1,"y":1,"sha256":"$hash","bytes":300,"minzoom":1,"maxzoom":2,"sourceIds":[]}"""
    private fun layer(s: String = text) = Layer.parse(s.encodeToByteArray(), "r1", "aerial")
    private fun index(cells: String = cell) = """{"schemaVersion":1,"layer":"aerial","release":"r1","cellZoom":1,"cells":[$cells]}""".encodeToByteArray()
    @Test fun publishedCellLayoutMatchesGeneralJsonAndEnforcesTheSameChecks() {
        val l = layer().copy(sourceIds = setOf("a", "b"), count = 2)
        val first = """{"bytes":300,"maxzoom":2,"minzoom":1,"sha256":"$hash","sourceIds":["a","b"],"x":0,"y":1}"""
        val second = first.replace("\"x\":0", "\"x\":1")
        val layout = """{"cellZoom":1,"cells":[$first,$second],"layer":"aerial","release":"r1","schemaVersion":1}"""
        fun read(text: String) = CellIndex.parse(text.encodeToByteArray(), l)
        val cells = read(layout).cells
        assertSame(cells.first().sourceIds, cells.last().sourceIds)
        val local = l.copy(sourceIds = setOf("Ōtorohanga", "b"))
        val unicode = layout.replace("\"a\"", "\"Ōtorohanga\"")
        assertNotNull(PublishedCells(unicode.encodeToByteArray()).read(local))
        val invalid = unicode.encodeToByteArray().also { it[it.indexOfFirst { byte -> byte < 0 }] = 0xff.toByte() }
        assertFails { CellIndex.parse(invalid, local) }
        assertEquals(CellIndex.parse((" " + unicode).encodeToByteArray(), local), CellIndex.parse(unicode.encodeToByteArray(), local))
        assertEquals(cells, read(" $layout").cells)
        assertEquals(cells, read(layout.replace("\"a\"", "\"\\u0061\"")).cells)
        assertEquals(cells, read(layout.replace("\"x\":0", "\"future\":[1],\"x\":0")).cells)
        assertEquals(Long.MAX_VALUE, read(layout.replace("300", Long.MAX_VALUE.toString())).cells.first().archive.blob.bytes)
        for (bad in listOf(layout.dropLast(1), "$layout!", layout.replace("300", "9223372036854775808"),
                layout.replace("300", "0"), layout.replace("300", "\"300\""),
                layout.replace("\"x\":0", "\"x\":4294967296"), layout.replace("minzoom\":1", "minzoom\":3"),
                layout.replace("\"a\"", "\"b\""), layout.replace("\"b\"", "\"c\""),
                layout.replace("r1", "r2"), layout.replace(hash, "z".repeat(64)),
                layout.replace("$first,$second", "$second,$first"), layout.replace(second, first))) {
            assertFails { read(bad) }
            assertFails { read(" $bad") }
        }
    }

    @Test fun parsesLayerAndCellIndex() {
        val l = layer()
        assertEquals(512, l.tileSize); assertEquals(100, l.overview!!.blob.bytes)
        assertEquals(1, CellIndex.parse(index(), l).cells.single().x)
        assertNull(layer(text.replace("\"overview\":{\"sha256\":\"$hash\",\"bytes\":100,\"minzoom\":0,\"maxzoom\":0},", "")).overview)
    }
    @Test fun rejectsInvalidLayerMetadata() {
        listOf(text.replace("\"none\"", "\"gzip\""), text.replace("\"raster\"", "\"vector\""),
            text.replace("166,-48,179,-34", "179,-48,166,-34"), text.replace("/v1/r/r1/t/", "https://elsewhere.invalid/v1/r/r1/t/"),
            text.replace("\"cellZoom\":1", "\"cellZoom\":0"), text.replace("\"tileSize\":512", "\"tileSize\":0"),
            text.replace("\"bytes\":200", "\"bytes\":8388609")).forEach { s -> assertFails { layer(s) } }
        assertFails { Layer.parse(ByteArray(JSON_LIMIT + 1), "r1", "aerial") }
    }
    @Test fun rejectsInvalidCellIndexAndSelectsOverview() {
        val l = layer()
        listOf(index("$cell,$cell"), index(cell.replace("\"x\":1", "\"x\":2")),
            index(cell.replace("\"maxzoom\":2", "\"maxzoom\":3")), index().decodeToString().replace("r1", "r2").encodeToByteArray())
            .forEach { bytes -> assertFails { CellIndex.parse(bytes, l) } }
        assertFails { CellIndex.parse(ByteArray(INDEX_LIMIT + 1), l) }
        val parsed = CellIndex.parse(index(), l)
        val polygon = AreaPlanner.bounds(Bounds(170.0, -45.0, 175.0, -40.0))
        val overview = AreaPlanner.plan(listOf(parsed), polygon, 0..0)
        assertEquals(listOf(l.overview!!.blob), overview.objects)
        assertEquals(0, AreaPlanner.plan(listOf(parsed), polygon, 3..3).totalBytes)
    }
}
