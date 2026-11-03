package nz.bushline.app.elevation

import nz.bushline.app.map.TestRelease
import nz.bushline.shared.elevation.DemEncoding
import nz.bushline.shared.elevation.DemFetch
import nz.bushline.shared.elevation.DemTile
import nz.bushline.shared.elevation.DemTiles
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Layer

/** An `elevation` layer shaped like the dev server's, with one LiDAR cell and one cell that includes the 8 m base. */
object DemFixture {
    private val HASH = "c".repeat(64)
    const val LIDAR_X = 995
    const val BASE_X = 996
    const val Y = 650

    fun source(id: String, title: String, datum: String, res: Double) = TestRelease.source(id, title, "LINZ",
        extra = ""","verticalDatum":"$datum","resolutionMetres":$res""")

    fun layerJson(dem: String = """{"encoding":"mapbox","baseShift":-10000.0,"interval":0.1,"nodata":"alpha0","unit":"metre"}""", tileSize: Int = 512) =
        """{"tilejson":"3.0.0","name":"Elevation","tiles":["/v1/r/r1/t/elevation/{z}/{x}/{y}"],"minzoom":5,"maxzoom":13,
        "bounds":[166,-48,179,-34],"attribution":"Elevation attribution","bushline":{"kind":"raster","format":"webp","tileCompression":"none",
        "tileSize":$tileSize,"cellZoom":10,"dem":$dem,"overview":{"sha256":"$HASH","bytes":5,"minzoom":5,"maxzoom":9},
        "cells":{"url":"/v1/r/r1/layers/elevation/cells.json","sha256":"$HASH","bytes":10,"count":2},
        "sources":[${source("lidar", "Canterbury LiDAR 1m DEM", "NZVD2016", 1.0)},${source("base", "New Zealand Contour-Interpolated 8m DEM", "unverified", 8.0)}]}}"""

    fun index(json: String = layerJson()): CellIndex {
        val layer = Layer.parse(json.toByteArray(), "r1", "elevation")
        fun cell(x: Int, src: String) = """{"x":$x,"y":$Y,"sha256":"$HASH","bytes":1,"minzoom":10,"maxzoom":13,"sourceIds":[$src]}"""
        return CellIndex.parse(("""{"schemaVersion":1,"layer":"elevation","release":"r1","cellZoom":10,"cells":[""" +
            cell(LIDAR_X, "\"lidar\"") + "," + cell(BASE_X, "\"lidar\",\"base\"") + "]}").toByteArray(), layer)
    }

    /** Flat 500 m terrain with a sea column (alpha 0) across the middle of [seaX]'s cell at z13. */
    fun tiles(index: CellIndex, seaX: Int? = null) = DemTiles { z, x, y ->
        val size = index.layer.tileSize
        val enc = DemEncoding.of(index.layer)!!
        val sea = seaX?.let { (it * 8 + 4) * size } // first world column of the middle z13 tile of that cell
        DemFetch.Found(DemTile.decode(IntArray(size * size) { i ->
            val c = x * size + i % size
            if (z == 13 && sea != null && c in sea until sea + size) 0 else (0xFF shl 24) or (((500 + 10000) / enc.interval).toInt())
        }, size, enc))
    }
}
