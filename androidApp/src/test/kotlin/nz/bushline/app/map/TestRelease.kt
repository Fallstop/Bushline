package nz.bushline.app.map

import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Layer
import nz.bushline.shared.tileapi.Release

/** A verified release built from layer and cell JSON in memory, with real-shaped source provenance. */
object TestRelease {
    private val HASH = "a".repeat(64)

    data class TestCell(val z: Int, val x: Int, val y: Int, val sources: List<String>, val max: Int = z)

    fun layer(id: String, kind: String, minZoom: Int, maxZoom: Int, sources: List<String>, cells: List<TestCell>): CellIndex {
        val cellZoom = cells.first().z
        val vector = if (kind == "vector") ""","vector_layers":[{"id":"earth","fields":{}}]""" else ""
        val schema = if (kind == "vector") ""","schema":{"name":"protomaps-basemap","version":"4.15.2"}""" else ""
        val json = """{"tilejson":"3.0.0","name":"Test $id","tiles":["/v1/r/r1/t/$id/{z}/{x}/{y}"],"minzoom":$minZoom,"maxzoom":$maxZoom,
            "bounds":[166,-48,179,-34],"attribution":"Attribution of $id"$vector,"bushline":{"kind":"$kind","format":"${if (kind == "vector") "mvt" else "avif"}",
            "tileCompression":"${if (kind == "vector") "gzip" else "none"}","tileSize":512,"cellZoom":$cellZoom,
            "cells":{"url":"/v1/r/r1/layers/$id/cells.json","sha256":"$HASH","bytes":10,"count":${cells.size}},
            "sources":[${sources.joinToString(",")}]$schema}}""".toByteArray()
        val layer = Layer.parse(json, "r1", id)
        val index = """{"schemaVersion":1,"layer":"$id","release":"r1","cellZoom":$cellZoom,"cells":[${cells.sortedWith(compareBy({ it.x }, { it.y })).joinToString(",") { c ->
            """{"x":${c.x},"y":${c.y},"sha256":"$HASH","bytes":10,"minzoom":${c.z},"maxzoom":${c.max},"sourceIds":[${c.sources.joinToString(",") { "\"$it\"" }}]}"""
        }}]}""".toByteArray()
        return CellIndex.parse(index, layer)
    }

    fun source(id: String, title: String, licensor: String, licence: String = "CC-BY-4.0", extra: String = "") =
        """{"id":"$id","title":"$title","licensors":["$licensor"],"producers":[],"licence":"$licence","licenceUrl":"https://example.org/l"$extra}"""

    fun of(vararg indices: CellIndex) = VerifiedRelease(Release("r1", "2026-11-02T18:35:20Z", emptyList(), emptyList()), indices.toList(), ByteArray(0))

    private const val LINZ = "Toitū Te Whenua Land Information New Zealand"

    /**
     * Anchorage (Abel Tasman) and Wellington each get one aerial survey, and one raster Topo50 sheet: releases
     * still carry that retired layer, which the app must ignore.
     */
    val NZ = of(
        layer("topo50", "raster", 8, 13, listOf(
            source("BQ25", "NZ Topo50 BQ25 - Tākaka", LINZ, extra = ""","edition":"v1-06""""),
            source("BQ31", "NZ Topo50 BQ31 - Wellington", LINZ),
        ), listOf(TestCell(10, 1004, 639, listOf("BQ25")), TestCell(10, 1009, 641, listOf("BQ31")))),
        layer("aerial", "raster", 12, 18, listOf(
            source("tasman", "Tasman 0.25m Rural Aerial Photos (2024-2025)", "Tasman District Council",
                extra = ""","captureStart":"2024-12-06","captureEnd":"2025-03-27","resolutionMetres":0.25"""),
            source("wgtn", "Wellington 0.075m Urban Aerial Photos (2021)", "Wellington City Council",
                extra = ""","captureStart":"2021-02-01","captureEnd":"2021-02-20","resolutionMetres":0.075"""),
        ), listOf(TestCell(12, 4016, 2559, listOf("tasman"), 18), TestCell(12, 4036, 2564, listOf("wgtn"), 18))),
        layer("satellite", "raster", 0, 12, listOf(
            source("s2", "New Zealand 10m Satellite Imagery (2025-2026)", "Planet",
                extra = ""","captureStart":"2025-09-01","captureEnd":"2026-04-30","resolutionMetres":10.0"""),
        ), listOf(TestCell(8, 251, 159, listOf("s2")), TestCell(8, 252, 160, listOf("s2")))),
        layer("osm", "vector", 0, 14, listOf(
            source("osm", "OpenStreetMap", "OpenStreetMap contributors", "ODbL-1.0", ""","sourceDate":"2026-10-31T04:00:00Z""""),
        ), listOf(TestCell(10, 1004, 639, listOf("osm")), TestCell(10, 1009, 641, listOf("osm")))),
    )
}
