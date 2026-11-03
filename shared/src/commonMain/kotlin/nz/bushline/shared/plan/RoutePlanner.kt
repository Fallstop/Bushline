package nz.bushline.shared.plan

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import kotlin.math.cos

/**
 * A point that survives serialization; [LatLon] stays a plain geometry type. Height and time are
 * only ever set from an imported file, and are left out of the JSON when absent.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Pt(
    val lat: Double,
    val lon: Double,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val ele: Double? = null,
    /** UTC epoch milliseconds, as recorded by whatever made the file. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val t: Long? = null,
) {
    val latLon get() = LatLon(lat, lon, ele)
    companion object { fun of(p: LatLon) = Pt(p.lat, p.lon) }
}

/**
 * How a leg got its shape. Straight legs are drawn dashed: nobody should mistake them for a path.
 * Imported legs are someone else's line, kept exactly as given and never re-routed.
 */
@Serializable
enum class LegMode { STRAIGHT, FOLLOWS_LINE, IMPORTED }

@Serializable
data class Leg(val mode: LegMode, val points: List<Pt>, val lineIds: List<String> = emptyList()) {
    val length: Double get() = Polyline.length(points.map { it.latLon })
}

/** One continuous line a leg may follow: a DOC track part now, a path from a routing graph later. */
data class Snappable(val id: String, val name: String, val points: List<LatLon>)

/** Where a point lands on a line: the nearest position, its segment, and how far away it is. */
data class OnLine(val line: Snappable, val point: LatLon, val segment: Int, val offset: Double)

/**
 * The lines as one network. Consecutive vertices are joined. Separate lines join only where one of
 * them ends within [joinMetres] of the other (an end-to-end or T junction); two lines merely passing
 * close mid-way, on opposite riverbanks or at a crossing without a junction, are never connected.
 */
class LineGraph(val lines: List<Snappable>, private val joinMetres: Double = 12.0) {
    private val node = lines.flatMapIndexed { li, l -> l.points.indices.map { li to it } }
    private val first = IntArray(lines.size).also { var n = 0; lines.forEachIndexed { i, l -> it[i] = n; n += l.points.size } }
    private val adj = Array(node.size) { mutableListOf<Pair<Int, Double>>() }

    private fun at(n: Int) = node[n].let { (li, vi) -> lines[li].points[vi] }
    private fun id(li: Int, vi: Int) = first[li] + vi
    private fun link(a: Int, b: Int, w: Double) { adj[a] += b to w; adj[b] += a to w }
    private fun isEnd(n: Int) = node[n].let { (li, vi) -> vi == 0 || vi == lines[li].points.lastIndex }

    init {
        lines.forEachIndexed { li, l -> for (v in 1 until l.points.size) link(id(li, v - 1), id(li, v), Geodesy.distance(l.points[v - 1], l.points[v])) }
        // A coarse grid keeps junction search near-linear in the number of vertices.
        val cell = joinMetres / 111_000.0
        val grid = HashMap<Pair<Long, Long>, MutableList<Int>>()
        node.indices.forEach { n -> at(n).let { p -> grid.getOrPut((p.lat / cell).toLong() to (p.lon / cell).toLong()) { mutableListOf() } += n } }
        node.indices.forEach { n ->
            val p = at(n)
            val cy = (p.lat / cell).toLong()
            val cx = (p.lon / cell).toLong()
            for (dy in -1L..1L) for (dx in -2L..2L) grid[(cy + dy) to (cx + dx)]?.forEach { m ->
                if (m > n && node[m].first != node[n].first && (isEnd(n) || isEnd(m))) {
                    val d = Geodesy.distance(p, at(m))
                    if (d <= joinMetres) link(n, m, d)
                }
            }
        }
    }

    /** Shortest path along the network between two projections, or null if they don't connect. */
    fun path(a: OnLine, b: OnLine): Pair<List<LatLon>, List<String>>? {
        val la = lines.indexOf(a.line)
        val lb = lines.indexOf(b.line)
        if (la < 0 || lb < 0) return null
        val start = node.size
        val end = node.size + 1
        val extra = HashMap<Int, MutableList<Pair<Int, Double>>>()
        fun temp(t: Int, on: OnLine, li: Int) {
            val s = id(li, on.segment)
            val e = id(li, on.segment + 1)
            extra.getOrPut(t) { mutableListOf() } += listOf(s to Geodesy.distance(on.point, at(s)), e to Geodesy.distance(on.point, at(e)))
            extra.getOrPut(s) { mutableListOf() } += t to Geodesy.distance(on.point, at(s))
            extra.getOrPut(e) { mutableListOf() } += t to Geodesy.distance(on.point, at(e))
        }
        temp(start, a, la); temp(end, b, lb)
        if (la == lb && a.segment == b.segment) extra.getValue(start) += end to Geodesy.distance(a.point, b.point)
        val dist = HashMap<Int, Double>().apply { put(start, 0.0) }
        val prev = HashMap<Int, Int>()
        val queue = MinHeap().apply { add(0.0, start) }
        while (queue.isNotEmpty()) {
            val (d, n) = queue.poll()
            if (n == end) break
            if (d > (dist[n] ?: Double.MAX_VALUE)) continue
            val edges = (if (n < node.size) adj[n] else emptyList<Pair<Int, Double>>()) + extra[n].orEmpty()
            for ((m, w) in edges) {
                val nd = d + w
                if (nd < (dist[m] ?: Double.MAX_VALUE)) { dist[m] = nd; prev[m] = n; queue.add(nd, m) }
            }
        }
        if (end !in dist) return null
        val order = generateSequence(end) { prev[it] }.toList().reversed()
        val pts = order.map { when (it) { start -> a.point; end -> b.point; else -> at(it) } }
        val used = order.filter { it < node.size }.map { lines[node[it].first].id }.distinct()
        return dedupe(pts) to used.ifEmpty { listOf(a.line.id) }
    }

    private fun dedupe(pts: List<LatLon>) = pts.fold(mutableListOf<LatLon>()) { acc, p -> if (acc.isEmpty() || Geodesy.distance(acc.last(), p) > 0.01) acc.add(p); acc }
}

/** Smallest-distance-first queue for the path search; common code has no PriorityQueue. */
private class MinHeap {
    private val keys = ArrayList<Double>()
    private val values = ArrayList<Int>()
    fun isNotEmpty() = keys.isNotEmpty()
    fun add(k: Double, v: Int) {
        keys += k; values += v
        var i = keys.size - 1
        while (i > 0) { val p = (i - 1) / 2; if (keys[p] <= keys[i]) break; swap(i, p); i = p }
    }
    fun poll(): Pair<Double, Int> {
        val top = keys[0] to values[0]
        val last = keys.size - 1
        swap(0, last); keys.removeAt(last); values.removeAt(last)
        var i = 0
        while (true) {
            val l = 2 * i + 1; val r = l + 1
            var m = i
            if (l < keys.size && keys[l] < keys[m]) m = l
            if (r < keys.size && keys[r] < keys[m]) m = r
            if (m == i) break
            swap(i, m); i = m
        }
        return top
    }
    private fun swap(a: Int, b: Int) { keys[a] = keys[b].also { keys[b] = keys[a] }; values[a] = values[b].also { values[b] = values[a] } }
}

/** Turns tapped waypoints into a route: legs follow the line network when both ends are on it. */
object RoutePlanner {
    const val SNAP_METRES = 35.0

    fun nearest(p: LatLon, lines: List<Snappable>, within: Double = SNAP_METRES): OnLine? =
        lines.mapNotNull { project(p, it) }.filter { it.offset <= within }.minByOrNull { it.offset }

    /** The tapped point moved onto a nearby line, or left where it was. */
    fun snap(p: LatLon, lines: List<Snappable>, within: Double = SNAP_METRES): LatLon = nearest(p, lines, within)?.point ?: p

    /** [candidates] narrows the lines an end may snap to; national data is too large to project onto in full. */
    fun leg(
        from: LatLon, to: LatLon, graph: LineGraph?, follow: Boolean = true, within: Double = SNAP_METRES,
        candidates: (LatLon) -> List<Snappable> = { graph?.lines.orEmpty() },
    ): Leg {
        val straight = Leg(LegMode.STRAIGHT, listOf(Pt.of(from), Pt.of(to)))
        if (!follow || graph == null) return straight
        val a = nearest(from, candidates(from), within) ?: return straight
        val b = nearest(to, candidates(to), within) ?: return straight
        val (path, ids) = graph.path(a, b) ?: return straight
        if (path.size < 2) return straight
        // A waypoint off the line (a hut, a saved place) is still where the leg starts or ends.
        val full = buildList {
            if (Geodesy.distance(from, path.first()) > 0.5) add(from)
            addAll(path)
            if (Geodesy.distance(to, path.last()) > 0.5) add(to)
        }
        return Leg(LegMode.FOLLOWS_LINE, full.map(Pt::of), ids)
    }

    fun legs(points: List<LatLon>, graph: LineGraph?, follow: Boolean = true): List<Leg> =
        points.zipWithNext().map { (a, b) -> leg(a, b, graph, follow) }

    /** A straight leg between two imported legs is the gap between two segments of a file, not a way to walk. */
    fun isGap(legs: List<Leg>, i: Int): Boolean = legs[i].mode == LegMode.STRAIGHT &&
        legs.getOrNull(i - 1)?.mode == LegMode.IMPORTED && legs.getOrNull(i + 1)?.mode == LegMode.IMPORTED

    /** Runs of legs between gaps; a route with no imported gaps is one part. */
    fun parts(legs: List<Leg>): List<List<Leg>> {
        val out = mutableListOf(mutableListOf<Leg>())
        legs.forEachIndexed { i, l -> if (isGap(legs, i)) out += mutableListOf<Leg>() else out.last() += l }
        return out.filter { it.isNotEmpty() }
    }

    /**
     * At most [maxPoints] of [points], dropping those that lie closest to the line through their
     * neighbours (Douglas–Peucker, tolerance doubled from half a metre until it fits). Ends are kept.
     */
    fun simplify(points: List<LatLon>, maxPoints: Int): List<LatLon> {
        if (points.size <= maxPoints) return points
        val kx = cos(Geodesy.toRadians(points.first().lat)) * 111_320.0
        val x = DoubleArray(points.size) { points[it].lon * kx }
        val y = DoubleArray(points.size) { points[it].lat * 110_574.0 }
        var tolerance = 0.5
        while (true) {
            val keep = BooleanArray(points.size).also { it[0] = true; it[it.lastIndex] = true }
            val stack = ArrayDeque(listOf(0 to points.lastIndex))
            while (stack.isNotEmpty()) {
                val (a, b) = stack.removeLast()
                var worst = -1
                var far = tolerance
                for (i in a + 1 until b) {
                    val d = offLine(x[i], y[i], x[a], y[a], x[b], y[b])
                    if (d > far) { far = d; worst = i }
                }
                if (worst > 0) { keep[worst] = true; stack.addLast(a to worst); stack.addLast(worst to b) }
            }
            if (keep.count { it } <= maxPoints) return points.filterIndexed { i, _ -> keep[i] }
            tolerance *= 2
        }
    }

    private fun offLine(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val qx = ax + dx * t - px
        val qy = ay + dy * t - py
        return kotlin.math.sqrt(qx * qx + qy * qy)
    }

    /** Distance along the legs, leaving out gaps in imported lines. */
    fun length(legs: List<Leg>): Double = legs.indices.filterNot { isGap(legs, it) }.sumOf { legs[it].length }

    /** The route as one line, with each shared leg end written once. */
    fun line(legs: List<Leg>): List<LatLon> = buildList {
        legs.forEachIndexed { i, l -> addAll((if (i == 0) l.points else l.points.drop(1)).map { it.latLon }) }
    }

    /** Nearest point on [line] in a local flat projection, which is accurate over hiking distances. */
    fun project(p: LatLon, line: Snappable): OnLine? {
        val pts = line.points
        if (pts.size < 2) return null
        val kx = cos(Geodesy.toRadians(p.lat))
        var best: OnLine? = null
        for (i in 0 until pts.size - 1) {
            val s = pts[i]
            val e = pts[i + 1]
            val dx = (e.lon - s.lon) * kx
            val dy = e.lat - s.lat
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (((p.lon - s.lon) * kx * dx + (p.lat - s.lat) * dy) / len2).coerceIn(0.0, 1.0)
            val q = LatLon(s.lat + dy * t, s.lon + (e.lon - s.lon) * t)
            val d = Geodesy.distance(p, q)
            if (best == null || d < best.offset) best = OnLine(line, q, i, d)
        }
        return best
    }
}
