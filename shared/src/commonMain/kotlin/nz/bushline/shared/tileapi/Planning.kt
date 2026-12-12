package nz.bushline.shared.tileapi

import kotlin.math.*

data class Tile(val z: Int, val x: Int, val y: Int) {
    init { require(z in 0..26 && x.toLong() in 0 until (1L shl z) && y.toLong() in 0 until (1L shl z)) }
    fun cell(cellZoom: Int): Pair<Int, Int>? {
        require(cellZoom in 0..26)
        return if (z < cellZoom) null else (x shr (z - cellZoom)) to (y shr (z - cellZoom))
    }
}
data class Point(val lon: Double, val lat: Double) {
    init { require(lon.isFinite() && lat.isFinite() && lon in -180.0..180.0 && lat in -90.0..90.0) }
}
data class DownloadPlan(val objects: List<Blob>, val missing: List<Blob>, val removedHashes: Set<String>) {
    val totalBytes: Long get() = objects.fold(0L) { sum, b -> checkedAdd(sum, b.bytes) }
    val downloadBytes: Long get() = missing.fold(0L) { sum, b -> checkedAdd(sum, b.bytes) }
}
private fun checkedAdd(a: Long, b: Long): Long { require(a <= Long.MAX_VALUE - b); return a + b }
object AreaPlanner {
    fun bounds(b: Bounds) = listOf(Point(b.west, b.south), Point(b.east, b.south), Point(b.east, b.north), Point(b.west, b.north))

    fun plan(indices: List<CellIndex>, polygon: List<Point>, zooms: IntRange,
             installedHashes: Set<String> = emptySet(), previousHashes: Set<String> = emptySet()): DownloadPlan {
        require(!zooms.isEmpty() && zooms.first >= 0 && zooms.last <= 26)
        val shape = Selection(polygon)
        return collect(indices, zooms, installedHashes, previousHashes) { index, cell ->
            shape.intersects(index.layer.cellZoom, cell.x, cell.y)
        }
    }

    internal inline fun collect(indices: List<CellIndex>, zooms: IntRange, installed: Set<String>, previous: Set<String>,
                                intersects: (CellIndex, Cell) -> Boolean): DownloadPlan {
        val refs = mutableListOf<Blob>()
        for (index in indices) {
            val layer = index.layer
            val low = maxOf(zooms.first, layer.minZoom)
            val high = minOf(zooms.last, layer.maxZoom)
            if (low > high) continue
            if (low < layer.cellZoom) layer.overview?.let { refs.add(it.blob) }
            if (high < layer.cellZoom) continue
            for (cell in index.cells) {
                val archive = cell.archive
                if (archive.minZoom <= high && archive.maxZoom >= low && intersects(index, cell)) refs.add(archive.blob)
            }
        }
        return combine(refs, installed, previous)
    }

    fun combine(refs: List<Blob>, installed: Set<String>, previous: Set<String>): DownloadPlan {
        val distinct = HashMap<String, Blob>()
        for (ref in refs) {
            val prior = distinct.put(ref.sha256, ref)
            require(prior == null || prior.bytes == ref.bytes)
        }
        val unique = distinct.values.sortedBy { it.sha256 }
        return DownloadPlan(unique, unique.filter { it.sha256 !in installed }, previous - distinct.keys)
    }
}

/** Project once per selection, independent of the number of layers, cell zooms and archives.
 * Boundary contact counts, including an edge crossing a cell with all its vertices outside. */
internal class Selection(polygon: List<Point>) {
    init {
        require(polygon.size >= 3 && polygon.distinct().size >= 3)
        require(abs(polygon.indices.sumOf { i ->
            val a = polygon[i]; val b = polygon[(i + 1) % polygon.size]
            a.lon * b.lat - b.lon * a.lat
        }) > 0)
    }
    private val xs = DoubleArray(polygon.size) { (polygon[it].lon + 180) / 360 }
    private val ys = DoubleArray(polygon.size) {
        val lat = polygon[it].lat.coerceIn(-85.0511287798066, 85.0511287798066) * PI / 180
        (1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2
    }
    fun <T> projected(make: (Double, Double) -> T) = List(xs.size) { make(xs[it], ys[it]) }

    private val minX = xs.min()
    private val minY = ys.min()
    private val maxX = xs.max()
    private val maxY = ys.max()

    /** Bounded iteration for individual tiles. Return false as soon as
     * a window would make too many requests, even for a very thin diagonal. */
    fun tiles(z: Int, halo: Double, limit: Int, visit: (Tile) -> Boolean): Boolean {
        val n = 1 shl z
        fun index(value: Double, extra: Double) = floor(value * n + extra).toInt().coerceIn(0, n - 1)
        val xs = index(minX, -halo)..index(maxX, halo)
        val ys = index(minY, -halo)..index(maxY, halo)
        if (xs.count().toLong() * ys.count() > limit * 16L) return false
        for (y in ys) for (x in xs) {
            if (intersects(z, x, y, halo / n) && !visit(Tile(z, x, y))) return false
        }
        return true
    }

    fun intersects(z: Int, x: Int, y: Int, margin: Double = 0.0): Boolean {
        val size = 1.0 / (1L shl z)
        val left = x * size - margin
        val top = y * size - margin
        val right = (x + 1) * size + margin
        val bottom = (y + 1) * size + margin
        if (maxX < left || minX > right || maxY < top || minY > bottom) return false
        var inside = false
        var j = xs.lastIndex
        for (i in xs.indices) {
            val ax = xs[j]; val ay = ys[j]
            val bx = xs[i]; val by = ys[i]
            j = i
            if (ax in left..right && ay in top..bottom) return true
            // If no boundary enters the cell, testing a single corner is sufficient.
            if ((ay > top) != (by > top) && left < (bx - ax) * (top - ay) / (by - ay) + ax) inside = !inside
            if (maxOf(ax, bx) < left || minOf(ax, bx) > right || maxOf(ay, by) < top || minOf(ay, by) > bottom) continue
            if (ax == bx || ay == by) return true
            val u = (left - ax) / (bx - ax)
            val v = (right - ax) / (bx - ax)
            val p = (top - ay) / (by - ay)
            val q = (bottom - ay) / (by - ay)
            if (maxOf(0.0, minOf(u, v), minOf(p, q)) <= minOf(1.0, maxOf(u, v), maxOf(p, q))) return true
        }
        return inside
    }
}
