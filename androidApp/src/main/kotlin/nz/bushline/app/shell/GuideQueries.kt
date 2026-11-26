package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon

/** How close a walk's start must be to a track's line for the track page to list it, when the walk has no line. */
const val WALK_ON_TRACK_METRES = 150.0

/** How close a track must be to a walk's start for the walk page to list it, when the walk has no line. */
const val TRACK_AT_WALK_METRES = 300.0

/** A track page lists at most this many walks, as the website does. */
private const val WALKS_ON_TRACK = 8

/**
 * DOC tracks for a walk page, as the website lists them (guideIndex.ts `tracksOf`): the pieces of the walk's
 * [line] in walking order, spurs left out ([pieceOfWalk]); for a walk with only a point, the tracks within
 * [TRACK_AT_WALK_METRES] of it, nearest first.
 */
fun DocSnapshot.tracksOf(walk: GuideRef, line: List<List<LatLon>>): List<DocTrack> {
    val bounds = walk.bounds ?: BoundingBox.around(line.flatten())
    if (line.isNotEmpty() && bounds != null) {
        val index = WalkIndex(line, walk.at)
        return tracks.asSequence().filter { t -> t.bounds?.let { nearBox(it, bounds, 30.0) } == true }
            .mapNotNull { t -> pieceOfWalk(t.parts, index)?.let { t to it.along } }
            .sortedBy { it.second }.map { it.first }.toList()
    }
    val at = walk.at ?: return emptyList()
    return tracks.asSequence().filter { t -> t.bounds?.let { nearBox(at, it, TRACK_AT_WALK_METRES) } == true }
        .map { t -> t to toLines(at, t.parts) }.filter { it.second < TRACK_AT_WALK_METRES }
        .sortedBy { it.second }.map { it.first }.toList()
}

/**
 * Walks on [track], as the website lists them (guideIndex.ts `walksOn`): those whose line shares a good
 * stretch of it, most shared first, then walks with only a point within [WALK_ON_TRACK_METRES] of it,
 * nearest first. [line] reads a walk's line (from storage).
 */
fun walksOn(walks: List<GuideRef>, track: DocTrack, line: (GuideRef) -> List<List<LatLon>>): List<GuideRef> {
    val bounds = track.bounds ?: return emptyList()
    val byLine = ArrayList<Pair<GuideRef, Double>>()
    val byPoint = ArrayList<Pair<GuideRef, Double>>()
    for (w in walks) {
        val wb = w.bounds
        if (wb != null) {
            if (!nearBox(wb, bounds, 30.0)) continue
            val l = line(w).ifEmpty { continue }
            sharesStretch(track.parts, l).takeIf { it > 0 }?.let { byLine += w to it }
        } else {
            val at = w.at ?: continue
            if (!nearBox(at, bounds, WALK_ON_TRACK_METRES)) continue
            toLines(at, track.parts).takeIf { it < WALK_ON_TRACK_METRES }?.let { byPoint += w to it }
        }
    }
    return (byLine.sortedByDescending { it.second } + byPoint.sortedBy { it.second }).take(WALKS_ON_TRACK).map { it.first }
}

/** Walks whose name has [query] in it, as search rows measured from [from]. */
fun walksNamed(walks: List<GuideRef>, query: String, from: LatLon, limit: Int): List<DocNear> =
    walks.filter { it.name.contains(query, true) }.mapNotNull { w ->
        w.at?.let { DocNear(w.id, w.name, DocKind.Walk, Geodesy.distance(from, it), Geodesy.bearing(from, it), it) }
    }.sortedBy { it.distance }.take(limit)

/** A walk's difficulty and time, for list rows: "Easy · 30 min one way". */
fun walkLine(w: GuideRef): String? = listOfNotNull(w.difficulty, w.time).joinToString(" · ").ifEmpty { null }
