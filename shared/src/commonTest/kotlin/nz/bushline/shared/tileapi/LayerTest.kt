package nz.bushline.shared.tileapi

import kotlin.test.*

class LayerTest {
    private val hash = "a".repeat(64)
    private val text = """{"tilejson":"3.0.0","name":"Test","tiles":["/v1/r/r1/t/aerial/{z}/{x}/{y}"],"minzoom":0,"maxzoom":2,"bounds":[166,-48,179,-34],"attribution":"Test","bushline":{"kind":"raster","format":"avif","tileCompression":"none","tileSize":512,"cellZoom":1,"overview":{"sha256":"$hash","bytes":100,"minzoom":0,"maxzoom":0},"cells":{"url":"/v1/r/r1/layers/aerial/cells.json","sha256":"$hash","bytes":200,"count":1},"sources":[]}}"""
    private val cell = """{"x":1,"y":1,"sha256":"$hash","bytes":300,"minzoom":1,"maxzoom":2,"sourceIds":[]}"""
    private fun layer(s: String = text) = Layer.parse(s.encodeToByteArray(), "r1", "aerial")
    private fun index(cells: String = cell) = """{"schemaVersion":1,"layer":"aerial","release":"r1","cellZoom":1,"cells":[$cells]}""".encodeToByteArray()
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
