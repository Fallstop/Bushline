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
        require(polygon.size >= 3 && polygon.distinct().size >= 3 && !zooms.isEmpty() && zooms.first >= 0 && zooms.last <= 26)
        require(abs(polygon.indices.sumOf { i -> val a = polygon[i]; val b = polygon[(i + 1) % polygon.size]; a.lon * b.lat - b.lon * a.lat }) > 0)
        val refs = indices.flatMap { index ->
            val l = index.layer
            val low = max(zooms.first, l.minZoom); val high = min(zooms.last, l.maxZoom)
            if (low > high) emptyList() else buildList {
                if (low < l.cellZoom) l.overview?.let { add(it.blob) }
                if (high >= l.cellZoom) index.cells.filter { it.archive.minZoom <= high && it.archive.maxZoom >= low && intersects(polygon, l.cellZoom, it.x, it.y) }
                    .forEach { add(it.archive.blob) }
            }
        }
        require(refs.groupBy { it.sha256 }.values.all { group -> group.map { it.bytes }.distinct().size == 1 })
        val unique = refs.distinctBy { it.sha256 }.sortedBy { it.sha256 }
        return DownloadPlan(unique, unique.filter { it.sha256 !in installedHashes }, previousHashes - unique.map { it.sha256 }.toSet())
    }

    private fun intersects(polygon: List<Point>, z: Int, x: Int, y: Int): Boolean {
        val n = (1L shl z).toDouble()
        val p = polygon.map { point ->
            val lat = point.lat.coerceIn(-85.0511287798066, 85.0511287798066) * PI / 180
            Pair((point.lon + 180) / 360 * n, (1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2 * n)
        }
        val left = x.toDouble(); val right = left + 1; val top = y.toDouble(); val bottom = top + 1
        if (p.any { it.first in left..right && it.second in top..bottom }) return true
        fun inside(px: Double, py: Double): Boolean {
            var yes = false
            p.indices.forEach { i ->
                val a = p[i]; val b = p[(i + 1) % p.size]
                if ((a.second > py) != (b.second > py) && px < (b.first - a.first) * (py - a.second) / (b.second - a.second) + a.first) yes = !yes
            }
            return yes
        }
        if (inside(left, top) || inside(right, top) || inside(left, bottom) || inside(right, bottom)) return true
        return p.indices.any { i ->
            val a = p[i]; val b = p[(i + 1) % p.size]
            var lo = 0.0; var hi = 1.0
            fun clip(start: Double, delta: Double, min: Double, max: Double): Boolean {
                if (delta == 0.0) return start in min..max
                val t1 = (min - start) / delta; val t2 = (max - start) / delta
                lo = maxOf(lo, minOf(t1, t2)); hi = minOf(hi, maxOf(t1, t2)); return lo <= hi
            }
            clip(a.first, b.first - a.first, left, right) && clip(a.second, b.second - a.second, top, bottom)
        }
    }
}
