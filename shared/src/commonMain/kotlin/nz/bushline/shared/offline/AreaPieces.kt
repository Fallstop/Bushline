package nz.bushline.shared.offline

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.tileapi.Blob
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.TileReceipt
import nz.bushline.shared.tileapi.Point
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The smallest thing a download makes durable, as ground: one archive of a release layer (a cell, or the
 * layer's overview, which covers the whole area) or one block of a Topo pack. [shapes] are the parts of
 * the area's ring the piece covers; [group] separates the overlapping levels of one layer.
 */
data class Piece(val key: String, val layer: String, val group: String, val bytes: Long, val shapes: List<List<Point>>, val cell: CellRef? = null)

/** A cell archive's place in its layer's grid, when the piece is exactly one cell. */
data class CellRef(val zoom: Int, val x: Int, val y: Int, val maxZoom: Int)

/** A Topo pack's square NZTM grid, read from its header: a level-n tile is 2^n level-0 tiles wide. */
data class TopoGrid(val originX: Double, val originY: Double, val tileSize: Double) {
    companion object {
        /** Null unless [head] starts with a pack header (magic, length, version, then three doubles). */
        fun read(head: ByteArray): TopoGrid? {
            if (head.size < 13 || head.copyOfRange(0, 8).decodeToString() != "TOPOPACK") return null
            var i = 12
            while (i < head.size && head[i].toInt() and 0x80 != 0) i++
            i++
            if (head.size < i + 24) return null
            fun f64(at: Int): Double {
                var bits = 0L
                for (k in 7 downTo 0) bits = (bits shl 8) or (head[at + k].toLong() and 0xff)
                return Double.fromBits(bits)
            }
            return TopoGrid(f64(i), f64(i + 8), f64(i + 16)).takeIf { it.originX.isFinite() && it.originY.isFinite() && it.tileSize > 0 }
        }
    }
}

object AreaPieces {
    fun topoKey(pack: String, level: Long, x: Long, y: Long) = "topo:$pack/$level/${x}_$y"

    /**
     * [objects] of a store download as pieces, in the order given. An archive several cells share (identical
     * bytes) covers all of them; one covering no part of [ring] keeps its bytes and has no shapes.
     */
    fun archives(indices: List<CellIndex>, ring: List<Point>, objects: List<Blob>): List<Piece> {
        val m = ring.map(::merc)
        val wanted = objects.map { it.sha256 }.toSet()
        val shapes = HashMap<String, MutableList<List<Point>>>()
        val layer = HashMap<String, Pair<String, String>>()
        val cells = HashMap<String, MutableList<CellRef>>()
        for (index in indices) {
            val l = index.layer
            l.overview?.blob?.sha256?.takeIf { it in wanted }?.let {
                shapes.getOrPut(it) { mutableListOf() }.add(ring); layer[it] = l.id to "${l.id}/overview"
            }
            val n = (1L shl l.cellZoom).toDouble()
            for (c in index.cells) {
                val sha = c.archive.blob.sha256
                if (sha !in wanted) continue
                layer.getOrPut(sha) { l.id to "${l.id}/cells" }
                cells.getOrPut(sha) { mutableListOf() }.add(CellRef(l.cellZoom, c.x, c.y, c.archive.maxZoom))
                val part = clip(m, c.x / n, c.y / n, (c.x + 1) / n, (c.y + 1) / n)
                if (part.size >= 3 && area(part) > 0) shapes.getOrPut(sha) { mutableListOf() }.add(part.map(::unmerc))
            }
        }
        return objects.distinctBy { it.sha256 }.map { b ->
            val (id, group) = layer[b.sha256] ?: ("" to "")
            Piece(b.sha256, id, group, b.bytes, shapes[b.sha256].orEmpty(), cells[b.sha256]?.singleOrNull())
        }
    }

    /** Repeated tiles transfer once. Edge pixels outside the ring still contribute bytes. */
    fun tiles(tiles: TileReceipt, ring: List<Point>): List<Piece> {
        val m = ring.map(::merc)
        val shapes = mutableMapOf<String, MutableList<List<Point>>>()
        val groups = mutableMapOf<String, String>()
        for ((t, blob) in tiles.parts) {
            if (blob == null) continue
            val n = (1L shl t.z).toDouble()
            val part = clip(m, t.x / n, t.y / n, (t.x + 1) / n, (t.y + 1) / n)
            if (part.size >= 3 && area(part) > 0) shapes.getOrPut(blob.sha256) { mutableListOf() }.add(part.map(::unmerc))
            groups.getOrPut(blob.sha256) { "${tiles.layer.id}/${t.z}" }
        }
        return tiles.blobs.map { b ->
            Piece(b.sha256, tiles.layer.id, groups.getValue(b.sha256), b.bytes, shapes[b.sha256].orEmpty())
        }
    }

    /** Blocks of one Topo pack ([tiles]: level, column, row, offset, length per block) as pieces of [ring]. */
    fun topo(pack: String, grid: TopoGrid, tiles: LongArray, ring: List<Point>): List<Piece> {
        val nztm = densify(ring).map { Nztm.forward(LatLon(it.lat, it.lon)).let { p -> Merc(p.easting, p.northing) } }
        return (0 until tiles.size / 5).map { i ->
            val level = tiles[i * 5]; val tx = tiles[i * 5 + 1]; val ty = tiles[i * 5 + 2]
            val size = grid.tileSize * (1L shl level.toInt().coerceIn(0, 30))
            val x0 = grid.originX + tx * size; val y0 = grid.originY + ty * size
            val part = clip(nztm, x0, y0, x0 + size, y0 + size)
            val shape = if (part.size >= 3 && area(part) > 0) listOf(part.map { Nztm.inverse(NztmPoint(it.x, it.y)).let { p -> Point(p.lon, p.lat) } }) else emptyList()
            Piece(topoKey(pack, level, tx, ty), "topo", "topo/$pack/$level", tiles[i * 5 + 4], shape)
        }
    }

    /**
     * Fetch a layer at a time, coarse first and then row by row from the north-west.
     * Repeated bytes take their earliest position. A small job needs ranks only for
     * its own archives, not for the thousands in the rest of the country.
     */
    fun fetchOrder(
        indices: List<CellIndex>, layerOrder: List<String>,
        tiles: List<TileReceipt> = emptyList(), archives: Set<String>? = null,
    ): Comparator<String> {
        val rank = HashMap<String, Triple<Int, Int, Long>>()
        fun layer(id: String) = layerOrder.indexOf(id).let { if (it < 0) layerOrder.size else it }
        fun put(sha: String, r: Int, zoom: Int, x: Int, y: Int) {
            val pos = Triple(r, zoom, y.toLong() shl 32 or x.toLong())
            val old = rank[sha]
            if (old == null || byPosition.compare(pos, old) < 0) rank[sha] = pos
        }
        for (index in indices) {
            val l = index.layer
            val r = layer(l.id)
            l.overview?.blob?.sha256?.let {
                if (archives == null || it in archives) put(it, r, -1, 0, 0)
            }
            for (c in index.cells) {
                val sha = c.archive.blob.sha256
                if (archives == null || sha in archives) put(sha, r, l.cellZoom, c.x, c.y)
            }
        }
        for (set in tiles) {
            val r = layer(set.layer.id)
            for ((t, b) in set.parts) if (b != null) put(b.sha256, r, t.z, t.x, t.y)
        }
        val last = Triple(Int.MAX_VALUE, 0, 0L)
        return compareBy<String, Triple<Int, Int, Long>>(byPosition) { rank[it] ?: last }.thenBy { it }
    }

    private val byPosition = compareBy<Triple<Int, Int, Long>>({ it.first }, { it.second }, { it.third })

    /**
     * The zoom at which to show a cell arriving square by square: about six squares across the ring, no finer
     * than the cell's own tiles and at most 32 squares across a cell.
     */
    fun squareZoom(ring: List<Point>, cell: CellRef): Int {
        val m = ring.map(::merc)
        val width = maxOf(m.maxOf { it.x } - m.minOf { it.x }, m.maxOf { it.y } - m.minOf { it.y }).coerceAtLeast(1e-12)
        val ideal = kotlin.math.floor(kotlin.math.ln(6 / width) / kotlin.math.ln(2.0)).toInt()
        return ideal.coerceIn(cell.zoom, minOf(cell.zoom + 5, cell.maxZoom))
    }

    /** Squares of [cell] at [zoom] that touch [ring], each clipped to it, keyed by [squareKey]. */
    fun squares(cell: CellRef, zoom: Int, ring: List<Point>): Map<Long, List<Point>> {
        val m = ring.map(::merc)
        val n = (1L shl zoom).toDouble()
        val k = zoom - cell.zoom
        val x0 = cell.x.toLong() shl k; val y0 = cell.y.toLong() shl k; val side = 1L shl k
        val lo = { v: Double -> kotlin.math.floor(v * n).toLong() }
        val xs = maxOf(x0, lo(m.minOf { it.x }))..minOf(x0 + side - 1, lo(m.maxOf { it.x }))
        val ys = maxOf(y0, lo(m.minOf { it.y }))..minOf(y0 + side - 1, lo(m.maxOf { it.y }))
        val out = HashMap<Long, List<Point>>()
        for (x in xs) for (y in ys) {
            val part = clip(m, x / n, y / n, (x + 1) / n, (y + 1) / n)
            if (part.size >= 3 && area(part) > 0) out[squareKey(x, y)] = part.map(::unmerc)
        }
        return out
    }

    fun squareKey(x: Long, y: Long) = (x shl 32) or y

    /** As in the pack selector, keep projected chords below about four kilometres.
     * A route boundary usually has hundreds of short edges that need no extra vertices. */
    internal fun densify(ring: List<Point>): List<Point> = buildList(ring.size) {
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val dx = b.lon - a.lon
            val dy = b.lat - a.lat
            val steps = ceil(maxOf(abs(dx), abs(dy)) * 28).toInt().coerceIn(1, 2048)
            add(a)
            for (k in 1 until steps) {
                val t = k.toDouble() / steps
                add(Point(a.lon + dx * t, a.lat + dy * t))
            }
        }
    }
}

internal fun unmerc(m: Merc): Point {
    val lon = (m.x * 360 - 180).coerceIn(-180.0, 180.0)
    val lat = atan(kotlin.math.sinh(PI * (1 - 2 * m.y))) * 180 / PI
    return Point(lon, lat.coerceIn(-90.0, 90.0))
}
