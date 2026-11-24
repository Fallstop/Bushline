package nz.bushline.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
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
 * Legs of a draft: worked out off the main thread, a leg at a time, and shared by the map and the Plan
 * page through one cache, so adding a point only routes the new leg. A followed leg goes over the walking
 * network (every road and track); the national DOC lines alone are what is left when the network cannot
 * answer, as on a phone that has never fetched it.
 */
object PlanLegs {
    private data class Key(val a: LatLon, val b: LatLon, val follow: Boolean, val net: String?)

    /** Set once at start-up; null in a build with no map server. */
    @Volatile var network: nz.bushline.app.topo.WalkNetwork? = null
    private val netName: String? get() = network?.name?.value

    private var graphOf: LineGraph? = null
    private var boxes: List<BoundingBox?> = emptyList()
    private val cache = object : LinkedHashMap<Key, Leg>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Leg>?) = size > 512
    }
    /**
     * Legs the network could not answer (a tile out of reach), as the DOC lines alone route them, and when.
     * They are drawn meanwhile and asked of the network again after [RETRY_MS], not on every tap.
     */
    private val stopgap = object : LinkedHashMap<Key, Pair<Leg, Long>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Pair<Leg, Long>>?) = size > 128
    }
    private const val RETRY_MS = 20_000L

    private var released = java.lang.ref.WeakReference<LineGraph>(null)

    /** Resets the cache and line bounds when the graph changes (new DOC data, or built at last); false for a released graph. */
    @Synchronized private fun on(graph: LineGraph?): Boolean {
        if (graphOf === graph) return true
        // A leg still routing for a plan that has closed must not bring its graph back.
        if (graph != null && graph === released.get()) return false
        graphOf = graph
        cache.clear()
        stopgap.clear()
        boxes = graph?.lines?.map { BoundingBox.around(it.points) }.orEmpty()
        return true
    }

    /** Drops the graph's line bounds and every routed leg; the next plan starts afresh. */
    @Synchronized fun forget() { graphOf?.let { released = java.lang.ref.WeakReference(it) }; on(null) }

    /** Lines whose bounds come within [within] metres of [p]; only these are worth projecting onto. */
    fun candidates(graph: LineGraph?, p: LatLon, within: Double = RoutePlanner.SNAP_METRES): List<Snappable> {
        graph ?: return emptyList()
        val b = synchronized(this) { if (on(graph)) boxes else null } ?: return emptyList()
        val dLat = within / 111_000.0
        val dLon = dLat / cos(Math.toRadians(p.lat)).coerceAtLeast(0.2)
        return graph.lines.filterIndexed { i, _ ->
            val box = b[i] ?: return@filterIndexed false
            p.lat in box.south - dLat..box.north + dLat && p.lon in box.west - dLon..box.east + dLon
        }
    }

    /** Every leg, routing the ones not yet known. Saved legs are reused as drawn while their ends and follow choice hold. */
    fun legs(plan: PlanDraft, graph: LineGraph?): List<Leg> = plan.points.zipWithNext().map { (a, b) ->
        kept(plan, a, b) ?: Key(a, b, plan.follow, netName).let { k -> cached(k, graph) ?: stopgap(k, graph, fresh = true) ?: route(k, graph) }
    }

    private fun route(k: Key, graph: LineGraph?): Leg {
        val net = network?.takeIf { k.follow && k.net != null }
        net?.leg(k.a, k.b)?.let { return it.also { leg -> store(k, graph, leg) } }
        val leg = RoutePlanner.leg(k.a, k.b, graph, k.follow) { p -> candidates(graph, p) }
        if (net == null) store(k, graph, leg) else hold(k, graph, leg)
        return leg
    }

    /** What is known now, with legs still being routed drawn straight. */
    fun known(plan: PlanDraft, graph: LineGraph?): List<Leg> = plan.points.zipWithNext().map { (a, b) ->
        kept(plan, a, b) ?: Key(a, b, plan.follow, netName).let { k -> cached(k, graph) ?: stopgap(k, graph, fresh = false) } ?: Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b)))
    }

    @Composable
    fun remember(plan: PlanDraft?, graph: LineGraph?): State<List<Leg>> {
        // The network arriving, or a newer one replacing it, routes the legs again.
        val net = network?.name?.collectAsState()?.value
        return produceState(plan?.let { known(it, graph) }.orEmpty(), plan?.points, plan?.follow, plan?.kept, graph, net) {
            value = plan?.let { p -> withContext(Dispatchers.Default) { nz.bushline.app.Perf.span("plan.legs") { legs(p, graph) } } }.orEmpty()
        }
    }

    /**
     * Imported legs are someone else's line, and the straight gap between two of them is a break in
     * that file: switching following on or off never re-routes either.
     */
    private fun kept(plan: PlanDraft, a: LatLon, b: LatLon) = plan.kept[a to b]?.takeIf { leg ->
        leg.mode == LegMode.IMPORTED || plan.follow == plan.keptFollow ||
            (leg.mode == LegMode.STRAIGHT && importedEnds(plan.kept).let { (ends, starts) -> a in ends && b in starts })
    }

    private var endsOf: Pair<Map<Pair<LatLon, LatLon>, Leg>, Pair<Set<LatLon>, Set<LatLon>>>? = null

    /** Where imported legs end and start, worked out once per kept map rather than per leg. */
    @Synchronized private fun importedEnds(kept: Map<Pair<LatLon, LatLon>, Leg>): Pair<Set<LatLon>, Set<LatLon>> {
        endsOf?.takeIf { it.first === kept }?.let { return it.second }
        val imported = kept.filterValues { it.mode == LegMode.IMPORTED }.keys
        return (imported.map { it.second }.toSet() to imported.map { it.first }.toSet()).also { endsOf = kept to it }
    }
    @Synchronized private fun cached(k: Key, graph: LineGraph?): Leg? = if (on(graph)) cache[k] else null
    @Synchronized private fun store(k: Key, graph: LineGraph?, leg: Leg) { if (graphOf === graph) { cache[k] = leg; stopgap.remove(k) } }
    @Synchronized private fun hold(k: Key, graph: LineGraph?, leg: Leg) { if (graphOf === graph) stopgap[k] = leg to System.currentTimeMillis() }
    @Synchronized private fun stopgap(k: Key, graph: LineGraph?, fresh: Boolean): Leg? =
        if (on(graph)) stopgap[k]?.takeIf { !fresh || System.currentTimeMillis() - it.second < RETRY_MS }?.first else null
}
