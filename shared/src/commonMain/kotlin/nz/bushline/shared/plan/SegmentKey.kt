package nz.bushline.shared.plan

/**
 * A duplicate *hint* for the import checklist, never a file integrity check. Hash the
 * entire original segment including times, heights and path warnings. The index keeps
 * one Long per segment so opening another GPX never has to read an archived route.
 */
internal fun segmentKey(points: List<Pt>, runs: List<LegRun>, previous: Long? = null): Long {
    var h = previous ?: -3750763034362895579L
    fun add(n: Long) { h = (h xor n) * 1099511628211L }
    var index = -1
    var stroke = 0L
    // Adjacent controls inside one segment share their junction.
    for (i in (if (previous != null) 1 else 0) until points.size) {
        if (index + 1 < runs.size && runs[index + 1].start < i) {
            val next = runs[++index]
            stroke = (next.kind + 1).toLong() * 2 + if (next.closed) 1 else 0
        }
        val p = points[i]
        add(p.lat.toBits())
        add(p.lon.toBits())
        add(p.ele?.toBits() ?: Double.NaN.toBits())
        add(p.t ?: Long.MIN_VALUE)
        add(stroke)
    }
    return h
}

fun List<Leg>.importedKeys(): List<Long> = buildList {
    var part: Int? = null
    for (leg in this@importedKeys) {
        if (leg.mode == LegMode.IMPORTED) {
            val prior = if (part != null && part == leg.filePart) removeAt(lastIndex) else null
            add(segmentKey(leg.points, leg.runs, prior))
        }
        part = leg.filePart
    }
}
