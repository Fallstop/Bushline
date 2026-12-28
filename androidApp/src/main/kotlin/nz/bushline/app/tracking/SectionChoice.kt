package nz.bushline.app.tracking

import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SectionMark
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
    /** Present when the choice came from a saved route or a previous walk. */
    val saved: SavedLine.Selection? = null,
) {
    fun applyTo(whole: SectionDefinition): SectionDefinition {
        require(trackId == whole.routeId)
        val start = startMetres.coerceIn(0.0, whole.endMetres)
        val end = (endMetres ?: whole.endMetres).coerceIn(start, whole.endMetres)
        return whole.copy(startMetres = start, endMetres = end, direction = direction)
    }
}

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
        return draft.applyTo(SectionDefinition(
            routeId = track.id,
            revision = packRevision,
            partId = partId(draft.partIndex),
            vertices = part.map { TrackVertex(it.lat, it.lon, elevation = null) },
            startMetres = 0.0,
            endMetres = length,
            marks = if (length > 0 && track.userStatus?.trim()?.uppercase() in setOf("CLSD", "CLOSED"))
                listOf(SectionMark(0.0, length, straight = false, closed = true)) else emptyList(),
        ))
    }

    fun partId(index: Int) = "part-${index + 1}"

    /** What a section's coordinates claim to be. [routes] are those saved, one of which it may be from. */
    fun source(def: SectionDefinition, routes: List<SavedRoute>): SourceKind {
        val route = routes.firstOrNull { "route:${it.id}" == def.routeId }
        return when {
            def.routeId.startsWith("walk:") -> SourceKind.GNSS
            !def.routeId.startsWith("route:") -> SourceKind.DOC_OUT_SR_4326
            route?.imported != null || route?.legs?.any { it.mode == LegMode.IMPORTED } == true -> SourceKind.DOCUMENTED_GEOMETRY
            else -> SourceKind.MAP_SELECTION
        }
    }

    /** The section's own stretch of the part, in travel order, for drawing on the map. */
    fun line(def: SectionDefinition): List<LatLon> {
        val pts = def.vertices.map { it.point }
        if (pts.size < 2) return pts
        val d = Polyline.cumulative(pts)
        if (def.startMetres == 0.0 && def.endMetres >= d.last()) {
            return if (def.direction == TravelDirection.FORWARD) pts else pts.asReversed()
        }
        val out = mutableListOf(at(pts, d, def.startMetres))
        for (i in pts.indices) if (d[i] > def.startMetres && d[i] < def.endMetres) out += pts[i]
        out += at(pts, d, def.endMetres)
        return if (def.direction == TravelDirection.FORWARD) out else out.asReversed()
    }

    class Stroke(val points: List<LatLon>, val straight: Boolean = false, val closed: Boolean = false)

    /** Reuse the same distance index and display vertices while dragging either thumb. */
    class Drawing(whole: SectionDefinition) {
        private val vertices = whole.vertices
        private val distances: DoubleArray
        private val indices: IntArray?

        init {
            val points = vertices.map { it.point }
            distances = Polyline.cumulative(points)
            indices = RoutePlanner.displayIndices(points)
        }

        private fun at(metres: Double): LatLon {
            if (metres <= 0) return vertices.first().point
            val found = distances.binarySearch(metres)
            if (found >= 0) return vertices[found].point
            val i = -found - 1
            if (i >= vertices.size) return vertices.last().point
            return Geodesy.interpolate(vertices[i - 1].point, vertices[i].point,
                (metres - distances[i - 1]) / (distances[i] - distances[i - 1]))
        }

        fun startPoint(def: SectionDefinition): LatLon {
            require(vertices === def.vertices)
            return at(if (def.direction == TravelDirection.REVERSE) def.endMetres else def.startMetres)
        }

        private fun index(i: Int) = indices?.get(i) ?: i

        /** Clip against exact distances. Insert each marking boundary even on a straight line. */
        fun strokes(def: SectionDefinition): List<Stroke> {
            require(vertices === def.vertices)
            if (def.endMetres <= def.startMetres) return emptyList()
            val reversed = def.direction == TravelDirection.REVERSE
            val out = mutableListOf<Stroke>()
            var from = def.startMetres
            var start = at(from)
            val size = indices?.size ?: vertices.size
            val first = distances.binarySearch(from).let { if (it >= 0) it else -it - 1 }
            var cursor = indices?.binarySearch(first)?.let { if (it >= 0) it else -it - 1 } ?: first
            fun draw(until: Double, mark: SectionMark? = null) {
                val to = minOf(until, def.endMetres)
                if (to <= from) return
                val part = mutableListOf(start)
                while (cursor < size && distances[index(cursor)] <= from) cursor++
                while (cursor < size && distances[index(cursor)] < to) part.add(vertices[index(cursor++)].point)
                start = at(to)
                part.add(start)
                out += Stroke(if (reversed) part.asReversed() else part, mark?.straight == true, mark?.closed == true)
                from = to
            }
            for (mark in def.marks) {
                if (mark.start >= def.endMetres) break
                if (mark.end <= from) continue
                draw(mark.start)
                draw(mark.end, mark)
            }
            draw(def.endMetres)
            return if (reversed) out.asReversed() else out
        }
    }

    fun strokes(def: SectionDefinition): List<Stroke> = Drawing(def).strokes(def)

    /** Where the walk begins, given the direction. */
    fun startPoint(def: SectionDefinition): LatLon {
        val at = if (def.direction == TravelDirection.REVERSE) def.endMetres else def.startMetres
        if (at <= 0) return def.vertices.first().point
        var a = def.vertices.first().point
        var distance = 0.0
        for (i in 1 until def.vertices.size) {
            val b = def.vertices[i].point
            val step = Geodesy.distance(a, b)
            if (step > 0 && distance + step >= at) return Geodesy.interpolate(a, b, (at - distance) / step)
            distance += step
            a = b
        }
        return a
    }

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
        return Geodesy.interpolate(a, b, t)
    }
}
