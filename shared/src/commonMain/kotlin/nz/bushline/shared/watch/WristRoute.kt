package nz.bushline.shared.watch

import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.ImportedFrom
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedRoute
import kotlin.math.abs

/** How far a distance along a route may be from the point it was measured to: they are in whole metres. */
private const val SAME_M = 1.5

/** This route as an imported one of the Library, with its gaps and what its maker named along it. The rest the Library finds for itself. */
fun WatchRoute.saved(id: String, now: Long): SavedRoute {
    val gaps = marks.filter { it.kind == WatchRoute.NO_TRACK && it.to > it.from }.sortedBy { it.from }
    // What is marked at the end has given that its name.
    val named = stops.filter { val kind = it.kind and (WatchRoute.ASIDE - 1); kind == WatchRoute.WAYPOINT || kind == WatchRoute.FINISH && it.name != WatchTold.FINISH }
    val line = Measured(points, metres)
    gaps.forEach { line.cut(it.from); line.cut(it.to) }
    named.forEach { stop -> if (gaps.none { stop.along > it.from && stop.along < it.to }) line.cut(stop.along) }
    val names = named.groupBy({ line.nearest(it.along) }, { it.name }).mapValues { (_, all) -> all.joinToString(", ") }

    val at = line.points.map { Pt.of(Nztm.inverse(it.at)) }
    val legs = ArrayList<Leg>()
    val ends = ArrayList<Pt>()
    val pointNames = HashMap<Int, String>()
    fun end(i: Int) {
        names[i]?.let { pointNames[ends.size] = it }
        ends += at[i]
    }
    for ((n, part) in line.between(gaps).withIndex()) {
        if (legs.isNotEmpty()) legs += Leg(LegMode.STRAIGHT, listOf(ends.last(), at[part.first]))
        end(part.first)
        val cuts = (part.first + 1 until part.last).filter { it in names } + part.last
        for ((from, to) in (listOf(part.first) + cuts).zipWithNext()) {
            legs += Leg(LegMode.IMPORTED, at.subList(from, to + 1).toList(), filePart = n.takeIf { cuts.size > 1 })
            end(to)
        }
    }
    return SavedRoute(id, name, ends, legs, now, now, imported = ImportedFrom(importedMillis = now), pointNames = pointNames)
}

/** A line whose points are known by how far along it they are. */
private class Measured(xy: DoubleArray, private val metres: Double) {
    class Point(val along: Double, val at: NztmPoint)

    val points = WatchRoute.alongs(xy, metres).mapIndexed { i, along -> Point(along, NztmPoint(xy[2 * i], xy[2 * i + 1])) }.toMutableList()

    fun nearest(along: Double) = points.indices.minBy { abs(points[it].along - along) }

    /** Sees that there is a point at [along]. */
    fun cut(along: Double) {
        if (along <= 0 || along >= metres || abs(points[nearest(along)].along - along) <= SAME_M) return
        val next = points.indexOfFirst { it.along > along }
        val a = points[next - 1]
        val b = points[next]
        val f = (along - a.along) / (b.along - a.along)
        points.add(next, Point(along, NztmPoint(a.at.easting + (b.at.easting - a.at.easting) * f, a.at.northing + (b.at.northing - a.at.northing) * f)))
    }

    /** What is left of the line without [gaps], by its points. */
    fun between(gaps: List<WatchRoute.Mark>): List<IntRange> {
        val parts = ArrayList<IntRange>()
        var from = 0
        for (gap in gaps) {
            parts += from..nearest(gap.from)
            from = maxOf(from, nearest(gap.to))
        }
        parts += from..points.lastIndex
        return parts.filter { it.last > it.first }.ifEmpty { listOf(points.indices) }
    }
}
