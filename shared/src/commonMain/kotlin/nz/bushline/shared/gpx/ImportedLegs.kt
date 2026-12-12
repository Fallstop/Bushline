package nz.bushline.shared.gpx

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LegRun
import nz.bushline.shared.plan.Pt

/**
 * Reattach Bushline's controls in their original order. Never move a vertex or route
 * over it. Each control can be consumed once, even when the track doubles back.
 */
internal class ImportedLegs {
    val legs = mutableListOf<Leg>()
    val ends = mutableListOf<Pt>()
    val names = mutableMapOf<Int, String>()
    private var part = 0

    fun append(segments: List<List<Pt>>, runs: Map<Int, List<LegRun>>, controls: List<GpxWaypoint>) {
        var control = 0
        fun label() = controls[control].name?.takeIf { it.isNotBlank() && it != (control + 1).toString() }
        fun named() {
            ends[ends.lastIndex] = controls[control].at
            label()?.let { names[ends.lastIndex] = it }
            control++
        }
        for ((i, points) in segments.withIndex()) {
            val last = legs.lastOrNull()?.points?.last()
            val first = points.first()
            if (last == null || !same(last, first)) {
                if (last != null) legs += Leg(LegMode.STRAIGHT, listOf(last, first))
                ends += Pt(first.lat, first.lon)
            }
            if (same(controls.getOrNull(control)?.at, first)) named()
            val spans = runs[i].orEmpty()
            var from = 0
            var span = 0
            fun cut(end: Int) {
                val line = if (from == 0 && end == points.lastIndex) points else points.subList(from, end + 1)
                val pieces = if (line === points || spans.isEmpty()) spans else buildList {
                    while (span < spans.size && spans[span].start < end) {
                        val next = spans.getOrNull(span + 1)?.start ?: points.lastIndex
                        val start = maxOf(from, spans[span].start)
                        var metres = 0.0
                        for (n in start until minOf(next, end))
                            metres += Geodesy.distance(points[n].latLon, points[n + 1].latLon)
                        add(spans[span].copy(start = start - from, metres = metres))
                        if (next > end) break
                        span++
                    }
                }
                legs += Leg(LegMode.IMPORTED, line, runs = pieces, filePart = if (line === points) null else part)
                ends += Pt(points[end].lat, points[end].lon)
                from = end
            }
            // Reserve the last control for the last endpoint, including on a circuit.
            var v = 1
            while (control < controls.lastIndex && v < points.lastIndex) {
                if (same(controls[control].at, points[v])) {
                    if (label() == null) control++ else {
                        cut(v)
                        named()
                    }
                }
                v++
            }
            cut(points.lastIndex)
            if (same(controls.getOrNull(control)?.at, points.last())) named()
            part++
        }
    }

    private fun same(a: Pt?, b: Pt) = a != null && a.lat == b.lat && a.lon == b.lon
}
