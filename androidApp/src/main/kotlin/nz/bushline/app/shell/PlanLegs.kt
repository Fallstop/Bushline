package nz.bushline.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LineGraph
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.Snappable
import kotlin.math.cos

/**
 * Legs of a draft over national DOC data: worked out off the main thread, a leg at a time, and
 * shared by the map and the Plan page through one cache, so adding a point only routes the new leg.
 */
object PlanLegs {
    private data class Key(val a: LatLon, val b: LatLon, val follow: Boolean)

    private var graphOf: LineGraph? = null
    private var boxes: List<BoundingBox?> = emptyList()
    private val cache = object : LinkedHashMap<Key, Leg>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Leg>?) = size > 512
    }

    /** Resets the cache and line bounds when the graph changes (new DOC data, or built at last). */
    @Synchronized private fun on(graph: LineGraph?) {
        if (graphOf === graph) return
        graphOf = graph
        cache.clear()
        boxes = graph?.lines?.map { BoundingBox.around(it.points) }.orEmpty()
    }

    /** Lines whose bounds come within [within] metres of [p]; only these are worth projecting onto. */
    fun candidates(graph: LineGraph?, p: LatLon, within: Double = RoutePlanner.SNAP_METRES): List<Snappable> {
        graph ?: return emptyList()
        val b = synchronized(this) { on(graph); boxes }
        val dLat = within / 111_000.0
        val dLon = dLat / cos(Math.toRadians(p.lat)).coerceAtLeast(0.2)
        return graph.lines.filterIndexed { i, _ ->
            val box = b[i] ?: return@filterIndexed false
            p.lat in box.south - dLat..box.north + dLat && p.lon in box.west - dLon..box.east + dLon
        }
    }

    /** Every leg, routing the ones not yet known. Saved legs are reused as drawn while their ends and follow choice hold. */
    fun legs(plan: PlanDraft, graph: LineGraph?): List<Leg> = plan.points.zipWithNext().map { (a, b) ->
        kept(plan, a, b) ?: Key(a, b, plan.follow).let { k ->
            cached(k, graph) ?: RoutePlanner.leg(a, b, graph, plan.follow) { p -> candidates(graph, p) }.also { store(k, graph, it) }
        }
    }

    /** What is known now, with legs still being routed drawn straight. */
    fun known(plan: PlanDraft, graph: LineGraph?): List<Leg> = plan.points.zipWithNext().map { (a, b) ->
        kept(plan, a, b) ?: cached(Key(a, b, plan.follow), graph) ?: Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))
    }

    @Composable
    fun remember(plan: PlanDraft?, graph: LineGraph?): State<List<Leg>> =
        produceState(plan?.let { known(it, graph) }.orEmpty(), plan?.points, plan?.follow, plan?.kept, graph) {
            value = plan?.let { p -> withContext(Dispatchers.Default) { legs(p, graph) } }.orEmpty()
        }

    /**
     * Imported legs are someone else's line, and the straight gap between two of them is a break in
     * that file: switching following on or off never re-routes either.
     */
    private fun kept(plan: PlanDraft, a: LatLon, b: LatLon) = plan.kept[a to b]?.takeIf { leg ->
        leg.mode == LegMode.IMPORTED || plan.follow == plan.keptFollow || (leg.mode == LegMode.STRAIGHT &&
            plan.kept.any { (k, l) -> k.second == a && l.mode == LegMode.IMPORTED } && plan.kept.any { (k, l) -> k.first == b && l.mode == LegMode.IMPORTED })
    }
    @Synchronized private fun cached(k: Key, graph: LineGraph?): Leg? { on(graph); return cache[k] }
    @Synchronized private fun store(k: Key, graph: LineGraph?, leg: Leg) { if (graphOf === graph) cache[k] = leg }
}
