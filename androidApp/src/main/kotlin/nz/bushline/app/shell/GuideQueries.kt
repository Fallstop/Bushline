package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

/** How close a walk's start must be to a track's line for the track page to list it. */
const val WALK_ON_TRACK_METRES = 150.0

/** How close a track must be to a walk's start for the walk page to list it. */
const val TRACK_AT_WALK_METRES = 300.0

/**
 * DOC walks that start on [track]: within [metres] of any of its pieces, by name. The guide's walks
 * are points at their start, so a walk that only passes along the track is not listed.
 */
fun walksOn(walks: List<GuideRef>, track: DocTrack, metres: Double = WALK_ON_TRACK_METRES): List<GuideRef> {
    val bounds = track.bounds ?: return emptyList()
    val degrees = metres / 111_000.0 / kotlin.math.cos(Math.toRadians(bounds.center.lat)).coerceAtLeast(0.2)
    val near = bounds.expandedBy(degrees)
    return walks.filter { w -> w.at?.let { it in near && Polyline.distanceToParts(it, track.parts) <= metres } == true }
        .sortedBy { it.name.lowercase() }
}

/** DOC tracks within [metres] of a walk's start, nearest first. */
fun DocSnapshot.tracksAt(at: LatLon, metres: Double = TRACK_AT_WALK_METRES, limit: Int = 4): List<DocNear> =
    near(at, metres, limit * 2).filter { it.kind == DocKind.Track }.take(limit)

/** Walks whose name has [query] in it, as search rows measured from [from]. */
fun walksNamed(walks: List<GuideRef>, query: String, from: LatLon, limit: Int): List<DocNear> =
    walks.filter { it.name.contains(query, true) }.mapNotNull { w ->
        w.at?.let { DocNear(w.id, w.name, DocKind.Walk, Geodesy.distance(from, it), Geodesy.bearing(from, it), it) }
    }.sortedBy { it.distance }.take(limit)

/** A walk's difficulty and time, for list rows: "Easy · 30 min one way". */
fun walkLine(w: GuideRef): String? = listOfNotNull(w.difficulty, w.time).joinToString(" · ").ifEmpty { null }
