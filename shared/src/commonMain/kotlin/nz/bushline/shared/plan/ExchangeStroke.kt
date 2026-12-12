package nz.bushline.shared.plan

import nz.bushline.shared.geo.Geodesy

/**
 * GPX 1.1 point type on the first *arrival* of a changed stretch. Applies to the edge
 * ending at that vertex and subsequent edges in this segment. The first point has no
 * incoming edge. Ordinary tracks and recordings need no extra bytes. Geometry remains
 * a regular trkseg in readers which know nothing about Bushline.
 */
@ConsistentCopyVisibility
internal data class ExchangeStroke private constructor(val kind: Int, val closed: Boolean, val type: String) {
    companion object {
        // A plain imported line carries no assertion about a mapped path or road surface.
        private val classes = mapOf(
            "line" to -1,
            "straight" to RunKind.OFF.code,
            "route" to RunKind.ROUTE.code,
            "vehicle" to RunKind.VEHICLE_TRACK.code,
            "ferry" to RunKind.FERRY.code,
        )
        private val types = classes.flatMap { (label, kind) ->
            listOf(ExchangeStroke(kind, false, "Bushline $label"), ExchangeStroke(kind, true, "Bushline closed $label"))
        }.associateBy { it.type }
        val plain = types.getValue("Bushline line")
        fun read(value: String?) = value?.let(types::get)
        fun of(mode: LegMode, run: LegRun?): ExchangeStroke {
            val label = if (mode == LegMode.STRAIGHT) "straight" else when (run?.ground) {
                Ground.OFF -> "straight"
                Ground.ROUTE -> "route"
                Ground.VEHICLE_TRACK -> "vehicle"
                Ground.FERRY -> "ferry"
                else -> "line"
            }
            return types.getValue(if (run?.closed == true) "Bushline closed $label" else "Bushline $label")
        }

        /** Distances always come from the imported coordinates. Only changes of type are stored. */
        fun runs(points: List<Pt>, changes: List<Pair<Int, ExchangeStroke>>): List<LegRun> {
            if (changes.isEmpty()) return emptyList()
            val spans = ArrayList<LegRun>(changes.size + 1)
            var start = 0
            var type = plain
            fun finish(end: Int) {
                if (end <= start) return
                var metres = 0.0
                var prev = points[start].latLon
                for (i in start + 1..end) {
                    val p = points[i].latLon
                    metres += Geodesy.distance(prev, p)
                    prev = p
                }
                spans += LegRun(start, type.kind, metres, closed = type.closed)
                start = end
            }
            for ((index, next) in changes) {
                if (next == type) continue
                finish(index)
                type = next
            }
            finish(points.lastIndex)
            return spans
        }
    }
}
