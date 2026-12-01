package nz.bushline.shared.offline

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.tileapi.*
import kotlin.math.abs
import kotlin.test.*

class AreaPiecesTest {
    private fun hash(c: Char) = c.toString().repeat(64)

    /** A cellZoom-1 layer: cell (0, 0) is the north-west quarter of the world. */
    private fun index(id: String, cells: List<Triple<Int, Int, Char>>, overview: Char? = null): CellIndex {
        val ov = overview?.let { ""","overview":{"sha256":"${hash(it)}","bytes":100,"minzoom":0,"maxzoom":0}""" } ?: ""
        val layer = Layer.parse("""{"tilejson":"3.0.0","name":"$id","tiles":["/v1/r/r1/t/$id/{z}/{x}/{y}"],"minzoom":${if (overview != null) 0 else 1},"maxzoom":4,
            "bounds":[-180,-85,180,85],"attribution":"x","bushline":{"kind":"raster","format":"avif","tileCompression":"none","tileSize":512,
            "cellZoom":1$ov,"cells":{"url":"/v1/r/r1/layers/$id/cells.json","sha256":"${hash('f')}","bytes":1,"count":${cells.size}},
            "sources":[]}}""".encodeToByteArray(), "r1", id)
        return CellIndex(layer, cells.map { (x, y, c) -> Cell(x, y, Archive(Blob(hash(c), 1000L), 1, 4), emptyList()) })
    }

    private fun shapeArea(s: List<Point>) = abs(s.indices.sumOf { i -> val a = s[i]; val b = s[(i + 1) % s.size]; a.lon * b.lat - b.lon * a.lat }) / 2

    @Test fun archivesAreClippedToTheRingAndSharedBytesCoverEveryCell() {
        // 'a' is the same bytes in two cells; 'c' lies outside the ring; the overview covers it all.
        val idx = index("osm", listOf(Triple(0, 0, 'a'), Triple(1, 0, 'a'), Triple(0, 1, 'b'), Triple(1, 1, 'c')), overview = '9')
        val ring = AreaPlanner.bounds(Bounds(-90.0, 10.0, 90.0, 60.0))
        val objects = listOf(Blob(hash('a'), 1000), Blob(hash('b'), 1000), Blob(hash('9'), 100))
        val pieces = AreaPieces.archives(listOf(idx), ring, objects)
        assertEquals(listOf(hash('a'), hash('b'), hash('9')), pieces.map { it.key })
        val a = pieces[0]
        assertEquals("osm", a.layer); assertEquals("osm/cells", a.group)
        assertEquals(2, a.shapes.size)
        a.shapes.flatten().forEach { assertTrue(it.lat in 9.99..60.01 && it.lon in -90.01..90.01, "$it") }
        assertTrue(abs(a.shapes.sumOf(::shapeArea) - 180 * 50) < 1, "both halves of the ring")
        assertTrue(pieces[1].shapes.isEmpty(), "the south-west cell misses the ring")
        assertEquals("osm/overview", pieces[2].group)
        assertEquals(listOf(ring), pieces[2].shapes)
    }

    @Test fun fetchOrderGoesByLayerThenOverviewThenRows() {
        val osm = index("osm", listOf(Triple(1, 1, 'd'), Triple(0, 1, 'e'), Triple(1, 0, 'b')), overview = '8')
        val aerial = index("aerial", listOf(Triple(0, 0, 'a')))
        val order = AreaPieces.fetchOrder(listOf(aerial, osm), listOf("osm", "aerial"))
        val sorted = listOf(hash('a'), hash('d'), hash('e'), hash('b'), hash('8'), hash('z')).sortedWith(order)
        assertEquals(listOf('8', 'b', 'e', 'd', 'a', 'z').map(::hash), sorted)
    }

    @Test fun topoGridIsReadFromThePackHeader() {
        val head = ByteArray(12 + 1 + 24)
        "TOPOPACK".encodeToByteArray().copyInto(head)
        head[12] = 4
        listOf(1_000_000.0, 4_700_000.0, 8000.0).forEachIndexed { k, v ->
            val bits = v.toBits()
            for (b in 0 until 8) head[13 + k * 8 + b] = (bits ushr (8 * b)).toByte()
        }
        assertEquals(TopoGrid(1_000_000.0, 4_700_000.0, 8000.0), TopoGrid.read(head))
        assertNull(TopoGrid.read("NOTAPACK".encodeToByteArray() + ByteArray(40)))
        assertNull(TopoGrid.read(head.copyOf(20)))
    }

    @Test fun topoBlocksClipTheRingInNztm() {
        val grid = TopoGrid(1_000_000.0, 4_700_000.0, 8000.0)
        val centre = Nztm.forward(LatLon(-41.0, 173.0))
        // A ring around one point, about 2 km across, and the level-0 block holding that point.
        val ring = listOf(LatLon(-41.01, 172.99), LatLon(-41.01, 173.01), LatLon(-40.99, 173.01), LatLon(-40.99, 172.99)).map { Point(it.lon, it.lat) }
        val tx = ((centre.easting - grid.originX) / 8000).toLong(); val ty = ((centre.northing - grid.originY) / 8000).toLong()
        val far = longArrayOf(0, tx + 5, ty, 0, 10)
        val pieces = AreaPieces.topo("topo50-x", grid, longArrayOf(0, tx, ty, 0, 500, 3, tx shr 3, ty shr 3, 500, 70) + far, ring)
        assertEquals(listOf("topo:topo50-x/0/${tx}_$ty", "topo:topo50-x/3/${tx shr 3}_${ty shr 3}", "topo:topo50-x/0/${tx + 5}_$ty"), pieces.map { it.key })
        assertEquals(listOf("topo/topo50-x/0", "topo/topo50-x/3", "topo/topo50-x/0"), pieces.map { it.group })
        assertEquals(500L, pieces[0].bytes)
        assertEquals(1, pieces[1].shapes.size)
        assertTrue(pieces[2].shapes.isEmpty())
        val whole = shapeArea(ring)
        assertTrue(pieces[1].shapes.sumOf(::shapeArea) in whole * 0.98..whole * 1.02, "the level-3 block holds the whole ring")
    }

    @Test fun fillCountsDurableBytesPerLayerAndWeighsLayersEvenly() {
        fun p(key: String, layer: String, group: String, bytes: Long) = Piece(key, layer, group, bytes, emptyList())
        val pieces = listOf(p("t0", "topo", "topo/a/0", 10), p("t3", "topo", "topo/a/3", 10), p("o", "osm", "osm/cells", 100), p("a", "aerial", "aerial/cells", 1000))
        val fill = AreaFill(pieces, mapOf("t0" to 10L, "t3" to 10L, "o" to 40L))
        assertEquals("o", fill.current?.key)
        assertEquals(0.4, fill.fraction(pieces[2]))
        assertEquals(listOf("topo", "osm", "aerial"), fill.layers.map { it.layer })
        assertTrue(fill.layers[0].finished)
        assertEquals(40L, fill.layers[1].done)
        assertEquals(0.0, fill.layers[2].fraction)
        assertEquals(1.0 / 6, fill.weight(pieces[0]))
        assertEquals(1.0 / 3, fill.weight(pieces[3]))
        assertNull(AreaFill(pieces, pieces.associate { it.key to it.bytes }).current)
    }
}
