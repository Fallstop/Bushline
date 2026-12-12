package nz.bushline.shared.tracking

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.RecordedPoint

/**
 * A walk as it is drawn and measured, built from its journal records in order: runs of positions,
 * where a gap or pause ends a run and nothing is joined or measured across it. The live panel and
 * the Library both read a walk through this, so the distance shown while walking is the one saved.
 */
class WalkTrail {
    // Append-only, including across pauses. A snapshot owns a fixed prefix of both arrays. Future
    // appends only write outside that prefix, even if a reader on the map thread is still using it.
    private var points = arrayOfNulls<RecordedPoint>(32)
    private var starts = IntArray(4)
    private var count = 0
    private var sections = 0
    private var newRun = true

    var metres: Double = 0.0
        private set

    fun take(record: SessionRecord) {
        when (record.kind) {
            RecordKind.FIX -> record.fix?.let { f ->
                val p = RecordedPoint(f.point, f.time.wallTimeMillis, f.horizontalAccuracyMetres)
                if (newRun) {
                    if (sections == starts.size) starts = starts.copyOf(starts.size * 2)
                    starts[sections++] = count
                    newRun = false
                } else metres += Geodesy.distance(points[count - 1]!!.at, p.at)
                if (count == points.size) points = points.copyOf(points.size * 2)
                points[count++] = p
            }
            // A resume always ends a run, even when a reader joined after the recovery pause.
            RecordKind.GAP, RecordKind.PAUSE, RecordKind.RESUME -> newRun = true
            else -> Unit
        }
    }

    /** Constant-time snapshots for the live map and the saved walk. */
    fun positions(): List<List<LatLon>> = snapshot { it.at }
    fun runs(): List<List<RecordedPoint>> = snapshot { it }

    private fun <T> snapshot(read: (RecordedPoint) -> T): List<List<T>> {
        if (count == 0) return emptyList()
        val data = points
        val offsets = starts
        val end = count
        val runs = sections
        return object : AbstractList<List<T>>() {
            override val size get() = runs
            override fun get(index: Int): List<T> {
                if (index !in 0 until size) throw IndexOutOfBoundsException()
                val start = offsets[index]
                val limit = if (index + 1 < runs) offsets[index + 1] else end
                return object : AbstractList<T>() {
                    override val size get() = limit - start
                    override fun get(index: Int): T {
                        if (index !in 0 until size) throw IndexOutOfBoundsException()
                        return read(data[start + index]!!)
                    }
                }
            }
        }
    }

    companion object {
        fun of(records: Iterable<SessionRecord>): WalkTrail = WalkTrail().apply { records.forEach(::take) }
    }
}
