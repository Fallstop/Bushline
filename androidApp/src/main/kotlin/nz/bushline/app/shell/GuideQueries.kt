package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

/** How close a walk's start must be to a track's line for the track page to list it, when the walk has no line. */
const val WALK_ON_TRACK_METRES = 150.0

/** How close a track must be to a walk's start for the walk page to list it, when the walk has no line. */
const val TRACK_AT_WALK_METRES = 300.0

/** How far apart two lines can be and still be the same path: DOC draws its tracks and walks separately. */
const val SAME_PATH_METRES = 40.0

/** A walk and a track share "a good stretch" when this much of one runs along the other, or half the shorter. */
const val SHARED_METRES = 250.0

/**
 * The segments of some lines, bucketed by area, so a point's distance to them is found without measuring
 * every segment: a long walk has thousands of vertices and is compared with dozens of tracks.
 */
class SegmentGrid(parts: List<List<LatLon>>) {
    private val cells = HashMap<Long, MutableList<Pair<LatLon, LatLon>>>()

    init {
        parts.forEach { part ->
            part.zipWithNext().forEach { seg ->
                val (a, b) = seg
                for (x in cell(minOf(a.lon, b.lon))..cell(maxOf(a.lon, b.lon)))
                    for (y in cell(minOf(a.lat, b.lat))..cell(maxOf(a.lat, b.lat))) cells.getOrPut(key(x, y)) { ArrayList() } += seg
            }
        }
    }

    /** Whether [p] is within [metres] (at most one cell) of any segment. */
    fun near(p: LatLon, metres: Double): Boolean {
        val x = cell(p.lon); val y = cell(p.lat)
        for (dx in -1..1) for (dy in -1..1) cells[key(x + dx, y + dy)]?.forEach { (a, b) ->
            if (Geodesy.distanceToSegment(p, a, b) <= metres) return true
        }
        return false
    }

    private fun cell(deg: Double) = kotlin.math.floor(deg / CELL).toLong()
    private fun key(x: Long, y: Long) = (x shl 32) xor (y and 0xffffffffL)

    private companion object { const val CELL = 0.005 }
}

/** The length of [a] lying within [metres] of [b]: segments whose both ends are that close. */
fun sharedLength(a: List<List<LatLon>>, b: SegmentGrid, metres: Double = SAME_PATH_METRES): Double =
    a.sumOf { part ->
        val near = part.map { b.near(it, metres) }
        part.indices.drop(1).sumOf { i -> if (near[i] && near[i - 1]) Geodesy.distance(part[i - 1], part[i]) else 0.0 }
    }

/** Whether two lines are the same path for a good stretch rather than crossing or touching. */
fun sharesStretch(shared: Double, aLength: Double, bLength: Double): Boolean =
    shared > 0 && shared >= minOf(SHARED_METRES, 0.5 * minOf(aLength, bLength))

private fun grown(box: BoundingBox, metres: Double) =
    box.expandedBy(metres / 111_000.0 / kotlin.math.cos(Math.toRadians(box.center.lat)).coerceAtLeast(0.2))

/**
 * DOC walks on [track], by name: those whose line runs along it for a good stretch, and those with only a
 * point that starts within [WALK_ON_TRACK_METRES] of it. [line] reads a walk's line (from storage).
 */
fun walksOn(walks: List<GuideRef>, track: DocTrack, line: (GuideRef) -> List<List<LatLon>>): List<GuideRef> {
    val box = track.bounds ?: return emptyList()
    val near = grown(box, WALK_ON_TRACK_METRES)
    val grid by lazy { SegmentGrid(track.parts) }
    return walks.filter { w ->
        val bounds = w.bounds
        if (bounds == null) return@filter w.at?.let { it in near && Polyline.distanceToParts(it, track.parts) <= WALK_ON_TRACK_METRES } == true
        if (!bounds.intersects(near)) return@filter false
        val l = line(w).ifEmpty { return@filter false }
        sharesStretch(sharedLength(l, grid), Polyline.partsLength(l), track.lengthMeters)
    }.sortedBy { it.name.lowercase() }
}

/**
 * DOC tracks running along a walk's [line] for a good stretch, in order from one end. DOC's line comes in
 * pieces in no set order, so the order is by distance from the end of the line nearer DOC's pin ([start],
 * else the line's first vertex): along the walk for a walk from A to B, which most are.
 */
fun DocSnapshot.tracksAlong(line: List<List<LatLon>>, start: LatLon? = null, limit: Int = 12): List<DocTrack> {
    val all = line.flatten()
    val box = BoundingBox.around(all) ?: return emptyList()
    val near = grown(box, SAME_PATH_METRES)
    val grid = SegmentGrid(line)
    val length = Polyline.partsLength(line)
    val a = all.maxBy { Geodesy.distance(all[0], it) }
    val b = all.maxBy { Geodesy.distance(a, it) }
    val from = start ?: all[0]
    val end = if (Geodesy.distance(from, b) < Geodesy.distance(from, a)) b else a
    return tracks.asSequence().filter { t -> t.bounds?.intersects(near) == true }
        .filter { t -> sharesStretch(sharedLength(t.parts, grid), t.lengthMeters, length) }
        .sortedBy { t -> Polyline.distanceToParts(end, t.parts) }
        .take(limit).toList()
}

/** DOC tracks within [metres] of a walk's start, nearest first: for walks the guide has only a point for. */
fun DocSnapshot.tracksAt(at: LatLon, metres: Double = TRACK_AT_WALK_METRES, limit: Int = 4): List<DocNear> =
    near(at, metres, limit * 2).filter { it.kind == DocKind.Track }.take(limit)

/** Walks whose name has [query] in it, as search rows measured from [from]. */
fun walksNamed(walks: List<GuideRef>, query: String, from: LatLon, limit: Int): List<DocNear> =
    walks.filter { it.name.contains(query, true) }.mapNotNull { w ->
        w.at?.let { DocNear(w.id, w.name, DocKind.Walk, Geodesy.distance(from, it), Geodesy.bearing(from, it), it) }
    }.sortedBy { it.distance }.take(limit)

/** A walk's difficulty and time, for list rows: "Easy · 30 min one way". */
fun walkLine(w: GuideRef): String? = listOfNotNull(w.difficulty, w.time).joinToString(" · ").ifEmpty { null }
