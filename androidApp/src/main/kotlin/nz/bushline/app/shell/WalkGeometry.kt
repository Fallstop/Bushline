package nz.bushline.app.shell

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/*
 * Which DOC tracks a DOC walk shares, and in what order. A port of the website's web/src/lib/walkGeometry.ts
 * (4edc5f9), kept to the same numbers so both clients list the same tracks: flat-earth metres per segment,
 * 30 m tolerance, samples every 20 m, part ends within 50 m joined into the main line.
 */

private const val KY = 110574.0
private fun kx(lat: Double) = 111320.0 * cos(Math.toRadians(lat))

fun metres(a: LatLon, b: LatLon): Double = hypot((a.lon - b.lon) * kx(a.lat), (a.lat - b.lat) * KY)

/** Metres along some lines. */
fun lengthOf(lines: List<List<LatLon>>): Double =
    lines.sumOf { l -> (1 until l.size).sumOf { i -> hypot((l[i].lon - l[i - 1].lon) * kx(l[i].lat), (l[i].lat - l[i - 1].lat) * KY) } }

/** Whether a point, or a box, lies within [m] metres of [b]. */
fun nearBox(p: BoundingBox, b: BoundingBox, m: Double): Boolean {
    val dy = m / KY
    val dx = m / kx((p.south + p.north) / 2)
    return p.east >= b.west - dx && p.west <= b.east + dx && p.north >= b.south - dy && p.south <= b.north + dy
}

fun nearBox(p: LatLon, b: BoundingBox, m: Double) = nearBox(BoundingBox(p.lon, p.lat, p.lon, p.lat), b, m)

/** [d] metres from some lines, [along] metres along them (in their order, end to end) to the nearest point. */
class Fix(val d: Double, val along: Double)

private fun toSegmentAt(p: LatLon, a: LatLon, b: LatLon, k: Double): Pair<Double, Double> {
    val ax = (a.lon - p.lon) * k; val ay = (a.lat - p.lat) * KY; val bx = (b.lon - p.lon) * k; val by = (b.lat - p.lat) * KY
    val dx = bx - ax; val dy = by - ay; val len = dx * dx + dy * dy
    val t = if (len > 0) (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0) else 0.0
    return hypot(ax + t * dx, ay + t * dy) to t
}

/** Metres from a point to the nearest point of some lines. */
fun toLines(p: LatLon, lines: List<List<LatLon>>): Double {
    val k = kx(p.lat)
    var best = Double.POSITIVE_INFINITY
    for (l in lines) {
        if (l.size == 1) best = minOf(best, hypot((l[0].lon - p.lon) * k, (l[0].lat - p.lat) * KY))
        for (i in 1 until l.size) best = minOf(best, toSegmentAt(p, l[i - 1], l[i], k).first)
    }
    return best
}

/** Some lines' segments in a grid of about 500 m cells; a point is measured against its cell and the eight around it. */
class ChainageIndex(lines: List<List<LatLon>>) {
    private class Segment(val a: LatLon, val b: LatLon, val from: Double, val len: Double)
    private val grid = HashMap<Long, MutableList<Segment>>()

    init {
        var from = 0.0
        for (l in lines) for (i in 1 until l.size) {
            val a = l[i - 1]; val b = l[i]
            val seg = Segment(a, b, from, hypot((b.lon - a.lon) * kx(b.lat), (b.lat - a.lat) * KY))
            from += seg.len
            for (x in cell(minOf(a.lon, b.lon))..cell(maxOf(a.lon, b.lon)))
                for (y in cell(minOf(a.lat, b.lat))..cell(maxOf(a.lat, b.lat))) grid.getOrPut(key(x, y)) { ArrayList() } += seg
        }
    }

    /** Infinitely far past roughly one cell. */
    fun at(p: LatLon): Fix {
        val cx = cell(p.lon); val cy = cell(p.lat); val k = kx(p.lat)
        var d = Double.POSITIVE_INFINITY; var along = 0.0
        for (x in cx - 1..cx + 1) for (y in cy - 1..cy + 1) grid[key(x, y)]?.forEach { s ->
            val (sd, t) = toSegmentAt(p, s.a, s.b, k)
            if (sd < d) { d = sd; along = s.from + t * s.len }
        }
        return Fix(d, along)
    }

    fun distance(p: LatLon): Double = at(p).d

    private fun cell(deg: Double) = floor(deg / 0.005).toLong()
    private fun key(x: Long, y: Long) = (x shl 32) xor (y and 0xffffffffL)
}

/** Points every [step] metres or less along some lines, each with the distance from the one before (0 at a line's start). */
private inline fun eachSample(lines: List<List<LatLon>>, step: Double, visit: (LatLon, Double) -> Unit) {
    for (l in lines) {
        if (l.isNotEmpty()) visit(l[0], 0.0)
        for (i in 1 until l.size) {
            val a = l[i - 1]; val b = l[i]
            val len = hypot((b.lon - a.lon) * kx(b.lat), (b.lat - a.lat) * KY)
            val n = maxOf(1, kotlin.math.ceil(len / step).toInt())
            for (j in 1..n) visit(LatLon(a.lat + (b.lat - a.lat) * j / n, a.lon + (b.lon - a.lon) * j / n), len / n)
        }
    }
}

/** Metres of [lines] within [tolerance] of whatever [near] measures, sampled every [step] metres. */
fun sharedLength(lines: List<List<LatLon>>, near: (LatLon) -> Double, tolerance: Double = 30.0, step: Double = 20.0): Double {
    var shared = 0.0; var prevIn = false
    eachSample(lines, step) { p, gap ->
        val inside = near(p) <= tolerance
        if (gap > 0 && inside && prevIn) shared += gap
        prevIn = inside
    }
    return shared
}

/**
 * The walk's main line, end to end: DOC stores a walk as parts in no set order, some of them side trips or
 * short connectors. Parts whose ends meet (within 50 m) are joined, the longest chain of them is the main
 * line, and it runs from the end nearer DOC's pin (often the start).
 */
fun mainLine(lines: List<List<LatLon>>, marker: LatLon?): List<LatLon> {
    val parts = lines.filter { it.size > 1 }
    if (parts.isEmpty()) return lines.firstOrNull().orEmpty()
    val ends = ArrayList<LatLon>()
    fun node(p: LatLon): Int = ends.indexOfFirst { metres(it, p) < 50 }.takeIf { it >= 0 } ?: ends.size.also { ends += p }
    class Edge(val l: List<LatLon>, val a: Int, val b: Int, val len: Double)
    val edges = parts.map { Edge(it, node(it.first()), node(it.last()), lengthOf(listOf(it))) }
    var bestLen = -1.0
    var best: List<Pair<List<LatLon>, Boolean>> = emptyList()
    var budget = 50_000 // a loop-rich walk settles for the best chain found so far
    val used = HashSet<Int>()
    val path = ArrayList<Pair<List<LatLon>, Boolean>>()
    fun walk(at: Int, len: Double) {
        if (len > bestLen) { bestLen = len; best = path.toList() }
        edges.forEachIndexed { i, e ->
            if (i in used || budget-- <= 0 || (e.a != at && e.b != at)) return@forEachIndexed
            used += i
            path += e.l to (e.a != at)
            walk(if (e.a == at) e.b else e.a, len + e.len)
            path.removeAt(path.lastIndex)
            used -= i
        }
    }
    for (n in ends.indices) walk(n, 0.0)
    val line = best.flatMapIndexed { k, (l, reversed) -> (if (reversed) l.reversed() else l).drop(if (k > 0) 1 else 0) }
    return if (marker != null && line.isNotEmpty() && metres(line.last(), marker) < metres(line.first(), marker)) line.reversed() else line
}

/** Every part in the order someone walking from [start] meets them: each next part has an end nearest the last one's far end. */
fun walkOrder(lines: List<List<LatLon>>, start: LatLon): List<LatLon> {
    val left = lines.filter { it.isNotEmpty() }.toMutableList()
    val out = ArrayList<LatLon>()
    var at = start
    while (left.isNotEmpty()) {
        var best = 0; var flip = false; var d = Double.POSITIVE_INFINITY
        left.forEachIndexed { i, l ->
            val a = metres(at, l.first()); val b = metres(at, l.last())
            if (minOf(a, b) < d) { d = minOf(a, b); best = i; flip = b < a }
        }
        val l = left.removeAt(best)
        out += if (flip) l.reversed() else l
        at = out.last()
    }
    return out
}

/** Of the two part ends farthest apart (the walk's extremes), the one nearer DOC's pin. */
fun walkStart(lines: List<List<LatLon>>, marker: LatLon?): LatLon {
    val ends = lines.filter { it.isNotEmpty() }.flatMap { listOf(it.first(), it.last()) }
    if (ends.isEmpty()) return LatLon(0.0, 0.0)
    var a = ends[0]; var b = ends[0]; var d = -1.0
    for (i in ends.indices) for (j in i + 1 until ends.size) {
        val m = metres(ends[i], ends[j])
        if (m > d) { a = ends[i]; b = ends[j]; d = m }
    }
    return if (marker != null && metres(b, marker) < metres(a, marker)) b else a
}

/** What [pieceOfWalk] needs about a walk, built once per walk. */
class WalkIndex(lines: List<List<LatLon>>, marker: LatLon?) {
    private val all = ChainageIndex(lines)
    private val main = ChainageIndex(listOf(mainLine(lines, marker)))
    private val order = ChainageIndex(listOf(walkOrder(lines, walkStart(lines, marker))))
    fun near(p: LatLon) = all.distance(p)
    fun nearMain(p: LatLon) = main.distance(p)
    fun orderAt(p: LatLon) = order.at(p)
}

/** A track as a piece of a walk: metres on the walk, and metres into the walk (walking order) where it starts. */
class Piece(val shared: Double, val along: Double)

/**
 * Null for a track that only touches, crosses or spurs off the walk: a piece needs 150 m on the walk, or,
 * if shorter than 300 m, to lie almost wholly (80%) on the walk's main line.
 */
fun pieceOfWalk(track: List<List<LatLon>>, walk: WalkIndex, tolerance: Double = 30.0): Piece? {
    var shared = 0.0; var onMain = 0.0; var along = Double.POSITIVE_INFINITY; var prevIn = false; var prevMain = false
    eachSample(track, 20.0) { p, gap ->
        val o = walk.orderAt(p)
        val inside = o.d <= tolerance
        val main = walk.nearMain(p) <= tolerance
        if (inside) along = minOf(along, o.along)
        if (gap > 0 && inside && prevIn) shared += gap
        if (gap > 0 && main && prevMain) onMain += gap
        prevIn = inside; prevMain = main
    }
    val len = lengthOf(track)
    return if (shared >= 150 || (len < 300 && onMain > 0 && onMain >= 0.8 * len)) Piece(shared, along) else null
}

/** Metres of [track] on [walk] when they share a good stretch (300 m, or half the shorter), else 0. */
fun sharesStretch(track: List<List<LatLon>>, walk: List<List<LatLon>>, walkNear: (LatLon) -> Double = ChainageIndex(walk)::distance): Double {
    val shared = sharedLength(track, walkNear)
    val need = minOf(300.0, 0.5 * minOf(lengthOf(track), lengthOf(walk)))
    return if (shared >= need && shared > 0) shared else 0.0
}
