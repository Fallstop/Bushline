package nz.bushline.shared.tracking

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.plan.RecordedPoint

/**
 * A walk as it is drawn and measured, built from its journal records in order: runs of positions,
 * where a gap or pause ends a run and nothing is joined or measured across it. The live panel and
 * the Library both read a walk through this, so the distance shown while walking is the one saved.
 */
class WalkTrail {
    private val done = mutableListOf<List<RecordedPoint>>()
    private var open = mutableListOf<RecordedPoint>()

    var metres: Double = 0.0
        private set

    fun take(record: SessionRecord) {
        when (record.kind) {
            RecordKind.FIX -> record.fix?.let { f ->
                val p = RecordedPoint(f.point, f.time.wallTimeMillis, f.horizontalAccuracyMetres)
                open.lastOrNull()?.let { metres += Geodesy.distance(it.at, p.at) }
                open.add(p)
            }
            // A resume always follows a pause in the journal; it also ends a run so a reader that joined
            // after recovery wrote its pause still never bridges the time the app was closed.
            RecordKind.GAP, RecordKind.PAUSE, RecordKind.RESUME -> if (open.isNotEmpty()) { done.add(open); open = mutableListOf() }
            else -> Unit
        }
    }

    /** A copy, safe to hand to another thread while this trail keeps growing. */
    fun runs(): List<List<RecordedPoint>> = if (open.isEmpty()) done.toList() else done + listOf(open.toList())

    companion object {
        fun of(records: Iterable<SessionRecord>): WalkTrail = WalkTrail().apply { records.forEach(::take) }
    }
}
