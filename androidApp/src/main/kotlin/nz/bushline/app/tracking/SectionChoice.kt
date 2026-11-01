package nz.bushline.app.tracking

import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.TrackVertex
import nz.bushline.shared.tracking.TravelDirection

/** What the user is choosing in route details: one source part, a direction and a stretch of it. */
data class SectionDraft(
    val trackId: String,
    val partIndex: Int = 0,
    val direction: TravelDirection = TravelDirection.FORWARD,
    val startMetres: Double = 0.0,
    /** Null means the end of the part. */
    val endMetres: Double? = null,
)

/**
 * Builds tracking sections from DOC track records. Each section is exactly one source part:
 * multipart records and separate DOC assets are never joined, because the source does not
 * promise they connect. Heights stay unknown: DOC geometry has no verified vertical datum.
 */
object SectionChoice {
    fun partLength(track: DocTrack, index: Int): Double = Polyline.length(track.parts[index])

    fun definition(track: DocTrack, packRevision: String, draft: SectionDraft): SectionDefinition {
        require(draft.trackId == track.id)
        val part = track.parts[draft.partIndex]
        val length = Polyline.length(part)
        val start = draft.startMetres.coerceIn(0.0, length)
        val end = (draft.endMetres ?: length).coerceIn(start, length)
        return SectionDefinition(
            routeId = track.id,
            revision = packRevision,
            partId = partId(draft.partIndex),
            vertices = part.map { TrackVertex(it.lat, it.lon, elevation = null) },
            startMetres = start,
            endMetres = end,
            direction = draft.direction,
        )
    }

    fun partId(index: Int) = "part-${index + 1}"

    /** The section's own stretch of the part, in travel order, for drawing on the map. */
    fun line(def: SectionDefinition): List<LatLon> {
        val pts = def.vertices.map { it.point }
        if (pts.size < 2) return pts
        val d = Polyline.cumulative(pts)
        val out = mutableListOf(at(pts, d, def.startMetres))
        for (i in pts.indices) if (d[i] > def.startMetres && d[i] < def.endMetres) out += pts[i]
        out += at(pts, d, def.endMetres)
        return if (def.direction == TravelDirection.FORWARD) out else out.reversed()
    }

    /** Where the walk begins, given the direction. */
    fun startPoint(def: SectionDefinition): LatLon = line(def).first()

    /** "north-west end" style wording for which end of the part a direction starts from. */
    fun endName(track: DocTrack, partIndex: Int, direction: TravelDirection): String {
        val part = track.parts[partIndex]
        val (from, to) = if (direction == TravelDirection.FORWARD) part.first() to part.last() else part.last() to part.first()
        if (Geodesy.distance(from, to) < 50) return if (direction == TravelDirection.FORWARD) "recorded start" else "recorded end"
        return "${compassWord(Geodesy.bearing(to, from))} end"
    }

    private fun compassWord(bearing: Double) =
        listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[((Geodesy.normalizeDegrees(bearing) + 22.5) / 45).toInt() % 8]

    private fun at(pts: List<LatLon>, d: DoubleArray, metres: Double): LatLon {
        val i = (1 until pts.size).firstOrNull { d[it] >= metres } ?: return pts.last()
        val span = d[i] - d[i - 1]
        val t = if (span <= 0) 0.0 else (metres - d[i - 1]) / span
        val a = pts[i - 1]
        val b = pts[i]
        return LatLon(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
    }
}
