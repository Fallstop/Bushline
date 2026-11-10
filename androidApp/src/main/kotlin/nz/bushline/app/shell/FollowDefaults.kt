package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.tracking.TravelDirection

/**
 * What following a DOC track starts with, so the usual case is one tap: the piece nearest you, walked
 * from its end nearest you. With no position yet, the longest piece from DOC's recorded start.
 */
object FollowDefaults {
    /** A fix this old still says which end you are at; it only picks a default the page shows and you can flip. */
    const val NEAR_SECONDS = 600L

    /** Where you were lately enough to choose an end by, or null. */
    fun near(live: LiveUi): LatLon? = live.location.fix?.takeIf { f -> live.ageSeconds(f)?.let { it <= NEAR_SECONDS } == true }?.point

    fun draft(track: DocTrack, near: LatLon?): SectionDraft {
        val parts = track.parts.withIndex().filter { it.value.size >= 2 }
        if (parts.isEmpty()) return SectionDraft(track.id)
        val (i, part) = if (near == null) parts.maxBy { Polyline.length(it.value) } else parts.minBy { Polyline.distanceTo(near, it.value) }
        val reverse = near != null && Geodesy.distance(near, part.last()) < Geodesy.distance(near, part.first())
        return SectionDraft(track.id, i, if (reverse) TravelDirection.REVERSE else TravelDirection.FORWARD)
    }

    /** The two ends of a piece in walking order. */
    fun ends(track: DocTrack, partIndex: Int, direction: TravelDirection): Pair<LatLon, LatLon> {
        val part = track.parts[partIndex]
        return if (direction == TravelDirection.FORWARD) part.first() to part.last() else part.last() to part.first()
    }

    /** A hut or campsite this close to an end names it: "Mueller Hut" says more than "the south-west end". */
    const val NAME_END_METRES = 300.0

    /** "Mueller Hut", or "the south-west end" when nothing named stands near [end]; [other] is the far end. */
    fun endName(end: LatLon, other: LatLon, doc: DocSnapshot?): String {
        doc?.near(end, NAME_END_METRES, 8)?.firstOrNull { it.kind != DocKind.Track }?.let { return it.name }
        if (Geodesy.distance(end, other) < 50) return "the start"
        return "the ${WORDS[((Geodesy.normalizeDegrees(Geodesy.bearing(other, end)) + 22.5) / 45).toInt() % 8]} end"
    }

    private val WORDS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
}
