package nz.bushline.app.tracking

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.strokes
import nz.bushline.shared.tracking.SectionMark
import nz.bushline.shared.tracking.SectionPoint
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.TrackVertex
import nz.bushline.shared.tracking.TravelDirection
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot

/**
 * A route or recording being previewed for following. Keep views of the original parts, but
 * only prepare the selected one for the session journal. Do this work off the UI thread.
 */
class SavedLine private constructor(
    val key: String,
    private val revision: String,
    val name: String,
    val pieces: List<Piece>,
) {
    class Piece(val points: List<LatLon>, val length: Double, val legs: List<Leg>, private val firstLeg: Int,
                private val names: Map<Int, String>) {
        /** Label leg boundaries by source index. A long route can double back or have identical endpoints. */
        fun labels(): Map<Int, String>? {
            if (names.isEmpty()) return emptyMap()
            val out = mutableMapOf<Int, String>()
            var remaining = SectionFrame.POINT_BUDGET
            var vertex = 0
            for (i in 0..legs.size) {
                val name = names[firstLeg + i]?.trim()
                if (!name.isNullOrEmpty()) {
                    // Keep a self-contained START frame even with thousands of imported controls.
                    // Include JSON field names, vertex, distance, escapes and UTF-8.
                    remaining -= 72
                    for (c in name) {
                        remaining -= when {
                            c < ' ' -> 6
                            c == '"' || c == '\\' || c.code in 128..2047 -> 2
                            c.code >= 2048 -> 3
                            else -> 1
                        }
                        if (remaining < 0) return null
                    }
                    out[vertex] = name
                }
                if (i < legs.size) vertex += legs[i].points.lastIndex
            }
            return out
        }
    }
    class Selection(val source: SavedLine, val bounds: BoundingBox, val whole: SectionDefinition?, val simplified: Boolean,
                    val namesOmitted: Boolean) {
        val drawing = whole?.let(SectionChoice::Drawing)
    }

    private fun initialIndex(near: LatLon?): Int {
        if (near == null || pieces.size <= 1) return 0
        val nearest = pieces.indices.minBy { Polyline.distanceTo(near, pieces[it].points) }
        val line = pieces[nearest].points
        // Only advance when also at the next start. A gap can span a whole country.
        val done = nearest < pieces.lastIndex && Geodesy.distance(near, line.last()) < END_METRES &&
            Geodesy.distance(near, line.first()) >= END_METRES &&
            Geodesy.distance(near, pieces[nearest + 1].points.first()) < END_METRES
        return if (done) nearest + 1 else nearest
    }

    fun select(index: Int, direction: TravelDirection = TravelDirection.FORWARD): SectionDraft {
        val points = pieces[index].points
        val partId = if (pieces.size == 1) "whole" else SectionChoice.partId(index)
        val labels = pieces[index].labels()
        val whole = prepare(pieces[index], partId, labels.orEmpty())
        val selection = Selection(this, requireNotNull(BoundingBox.around(points)), whole, points.size > MAX_VERTICES, labels == null)
        return SectionDraft(key, index, direction, saved = selection)
    }

    companion object {
        private const val END_METRES = 50.0
        /** The session header must fit in one journal record, even after splitting long steps. */
        private const val MAX_VERTICES = SectionFrame.MAX_VERTICES

        fun route(route: SavedRoute, near: LatLon?): SectionDraft? {
            require(route.archive == null) { "Open the full route before following" }
            return start("route:${route.id}", route.updatedMillis.toString(), route.name, route.parts, near,
                RoutePlanner.parts(route.legs), route.pointNames)
        }

        fun walk(walk: RecordingSummary, near: LatLon?): SectionDraft? {
            require(walk.index == null) { "Open the full walk before following" }
            return start("walk:${walk.id}", walk.endedMillis.toString(), walk.title, walk.lines, near, emptyList())
        }

        fun guide(id: String, revision: String, name: String, parts: List<List<LatLon>>, near: LatLon?) =
            start(id, revision, name, parts, near, emptyList())

        private fun start(key: String, revision: String, name: String, parts: List<List<LatLon>>, near: LatLon?,
                          legs: List<List<Leg>>, names: Map<Int, String> = emptyMap()): SectionDraft? {
            var first = 0
            val pieces = parts.mapIndexedNotNull { i, line ->
                val length = Polyline.length(line)
                val part = legs.getOrNull(i).orEmpty()
                val start = first
                first += part.size + 1 // one spacer leg for each gap
                if (length >= 1.0) Piece(line, length, part, start, names) else null
            }
            if (pieces.isEmpty()) return null
            val source = SavedLine(key, revision, name, pieces)
            return source.select(source.initialIndex(near))
        }

    }

    /** Adjacent legs with identical markings can share a single simplification pass. */
    private class Span(val start: Int, val straight: Boolean, val closed: Boolean)

    private fun spans(piece: Piece, labels: Map<Int, String>): List<Span> {
        if (piece.legs.isEmpty()) return listOf(Span(0, false, false))
        val out = mutableListOf<Span>()
        var offset = 0
        for (leg in piece.legs) for (stroke in leg.strokes()) {
            if (stroke.points.size < 2) continue
            val last = out.lastOrNull()
            if (last == null || last.straight != stroke.straight || last.closed != stroke.closed || offset in labels) {
                out += Span(offset, stroke.straight, stroke.closed)
            }
            offset += stroke.points.lastIndex
        }
        return out.takeIf { offset == piece.points.lastIndex }.orEmpty()
    }

    private fun prepare(piece: Piece, partId: String, labels: Map<Int, String>): SectionDefinition? {
        val points = piece.points
        if (points.any { abs(it.lat) >= 85 }) return null
        val spans = spans(piece, labels)
        if (spans.isEmpty() || spans.size >= MAX_VERTICES) return null
        val vertices = ArrayList<TrackVertex>(minOf(MAX_VERTICES, points.size))
        val marks = mutableListOf<SectionMark>()
        val controls = mutableListOf<SectionPoint>()
        var distance = 0.0
        var last = points.first()
        fun append(p: LatLon) {
            distance += Geodesy.distance(last, p)
            vertices.add(TrackVertex(p.lat, p.lon))
            last = p
        }
        append(last)
        labels[0]?.let { controls += SectionPoint(0, 0.0, it) }
        for ((index, span) in spans.withIndex()) {
            val end = spans.getOrNull(index + 1)?.start ?: points.lastIndex
            // A simplification must never lose a change from mapped to straight or closed.
            val available = MAX_VERTICES - 1 - spans.size
            val extra = available.toLong() * (end - span.start) / points.lastIndex
            val input = points.subList(span.start, end + 1)
            val line = if (points.size <= MAX_VERTICES) input else RoutePlanner.simplify(input, 2 + extra.toInt())
            val start = distance
            for (i in 1 until line.size) {
                val a = line[i-1]
                val b = line[i]
                // Bound the interpolated path at the latitude closest to the equator.
                if (Geodesy.distance(a, b) > 20_000) {
                    val lat = if (a.lat * b.lat <= 0.0) 0.0 else minOf(abs(a.lat), abs(b.lat))
                    val dx = Geodesy.longitudeDelta(a.lon, b.lon) * cos(Geodesy.toRadians(lat))
                    val metres = Geodesy.toRadians(hypot(dx, b.lat - a.lat)) * Geodesy.EARTH_RADIUS_M
                    val n = ceil(metres / 15_000).toInt()
                    if (vertices.size + n > MAX_VERTICES) return null
                    for (j in 1 until n) append(Geodesy.interpolate(a, b, j.toDouble() / n))
                }
                if (vertices.size >= MAX_VERTICES) return null
                append(b)
            }
            labels[end]?.let { controls += SectionPoint(vertices.lastIndex, distance, it) }
            if ((span.straight || span.closed) && distance > start) {
                val previous = marks.lastOrNull()
                if (previous != null && previous.end == start && previous.straight == span.straight && previous.closed == span.closed)
                    marks[marks.lastIndex] = previous.copy(end = distance)
                else marks += SectionMark(start, distance, span.straight, span.closed)
            }
        }
        if (distance < 1.0) return null
        return SectionDefinition(key, revision, partId, vertices, 0.0, distance, marks = marks, points = controls)
    }
}
