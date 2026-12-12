package nz.bushline.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nz.bushline.app.Perf
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.topo.WalkNetwork
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LineGraph
import nz.bushline.shared.offline.AreaGeometry
import nz.bushline.shared.offline.DrawnBoundary
import nz.bushline.shared.tileapi.Point
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.Snappable
import kotlin.math.cos

/** Straight placeholders are for immediate feedback only. Saving uses the finished preview. */
data class PlanPreview(val legs: List<Leg>, val ready: Boolean, val roads: Boolean, val loop: MeasuredLoop? = null)

/** Only a straight measurement follows exactly the outline made by its corners.
 * A path route or a missing-network fallback can take a different line. */
val PlanDraft.straightMeasure get() = measuring && !follow && legModes.values.none { it } && kept == null

class MeasuredLoop(points: List<LatLon>) {
    val ring = points.dropLast(1).map { Point(it.lon, it.lat) }
    val problem = DrawnBoundary.validate(ring)
    val km2 = if (problem == null) AreaGeometry.size(ring).areaKm2 else null
    val canDownload = km2 != null && ring.size <= DrawnBoundary.LIMIT &&
        ring.all { it.lon in 155.0..180.0 && it.lat in -56.0..-25.0 }
}

/**
 * GPX segments and their gaps lead an imported route. Edits can extend them, never split or
 * reorder them. Two loops with identical endpoints must not collapse into the same map entry.
 * Other saved legs can shift index on insert or removal, so match those by endpoints as needed.
 */
class OriginalLegs(
    private val points: List<LatLon>,
    private val legs: List<Leg>,
    private val modes: Map<Int, Boolean> = emptyMap(),
) {
    init { require(points.size == legs.size + 1) }
    val pinned = buildSet {
        legs.forEachIndexed { i, leg -> if (leg.mode == LegMode.IMPORTED) { add(i); add(i + 1) } }
    }
    /** Views over the old vertices. Keep each run on its original stretch when walking back. */
    private val reverse by lazy {
        OriginalLegs(points.asReversed(), legs.asReversed().map { leg ->
            val runs = leg.runs.indices.reversed().map { i ->
                val end = leg.runs.getOrNull(i + 1)?.start ?: leg.points.lastIndex
                leg.runs[i].copy(start = leg.points.lastIndex - end)
            }
            leg.copy(points = leg.points.asReversed(), lineIds = leg.lineIds.asReversed(), runs = runs)
        }, modes.mapKeys { legs.lastIndex - it.key })
    }

    fun oriented(backward: Boolean) = if (backward && pinned.isEmpty()) reverse else this
    private val shifted by lazy {
        buildMap {
            legs.forEachIndexed { i, leg ->
                if (leg.mode != LegMode.IMPORTED && !RoutePlanner.isGap(legs, i)) put(points[i] to points[i + 1], i)
            }
        }
    }

    fun get(index: Int, a: LatLon, b: LatLon, follow: Boolean, originalFollow: Boolean): Leg? {
        val i = if (index in legs.indices && points[index] == a && points[index + 1] == b) index else shifted[a to b] ?: return null
        val leg = legs[i]
        return leg.takeIf { follow == (modes[i] ?: originalFollow) || it.mode == LegMode.IMPORTED || RoutePlanner.isGap(legs, i) }
    }
}

/**
 * One drawing session, shared by the map, editor and Save. Only a failed network lookup needs the
 * DOC line index. Only a plausible DOC leg needs the much larger junction graph. No cache outlives
 * the session or crosses a change of network or DOC revision.
 */
class PlanLegs(
    doc: DocSnapshot? = null,
    private val network: WalkNetwork? = null,
    graph: LineGraph? = null,
) {
    private val lines by lazy { graph?.lines ?: PlanMath.lines(doc) }
    private val boxes by lazy { lines.map { BoundingBox.around(it.points) } }
    private val fallback = lazy { graph ?: LineGraph(lines) }
    internal val builtGraph get() = fallback.isInitialized()
    private val routing = Mutex()
    private data class Key(val a: LatLon, val b: LatLon)
    private data class Answer(val leg: Leg, val retryAt: Long)
    private val cache = object : LinkedHashMap<Key, Answer>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Answer>?) = size > 512
    }

    /** Bounds reject distant lines before any expensive segment projections. Worker threads only. */
    fun candidates(p: LatLon, within: Double = RoutePlanner.SNAP_METRES): List<Snappable> {
        val bounds = boxes
        val dLat = within / 111_000.0
        val dLon = dLat / cos(Math.toRadians(p.lat)).coerceAtLeast(0.2)
        return lines.filterIndexed { i, _ ->
            val box = bounds[i] ?: return@filterIndexed false
            p.lat in box.south - dLat..box.north + dLat && p.lon in box.west - dLon..box.east + dLon
        }
    }

    fun place(at: LatLon, plan: PlanDraft, hut: Boolean): LatLon {
        if (!plan.snapForEdit()) return at
        val site = at.takeIf { hut }
        return if (network != null) PlanMath.placeOnNetwork(at, site, network::snap)
        else PlanMath.place(at, plan, ::candidates, site)
    }

    private fun straight(k: Key) = Leg(LegMode.STRAIGHT, listOf(Pt.of(k.a), Pt.of(k.b)))

    /** Never hold the cache lock over I/O, graph construction or pathfinding. */
    private fun route(k: Key): Leg {
        val native = network?.leg(k.a, k.b)
        val leg = native ?: run {
            val from = candidates(k.a)
            val to = candidates(k.b)
            if (from.isEmpty() || to.isEmpty()) straight(k)
            else RoutePlanner.leg(k.a, k.b, fallback.value) { if (it == k.a) from else to }
        }
        // A missing tile may be reachable on the next edit. Avoid retrying on every tap.
        val until = if (native == null && network != null) System.nanoTime() + 20_000_000_000L else Long.MAX_VALUE
        synchronized(cache) { cache[k] = Answer(leg, until) }
        return leg
    }

    private fun preview(plan: PlanDraft, resolve: Boolean, check: () -> Unit = {}): PlanPreview {
        var ready = true
        val now = System.nanoTime()
        val original = plan.kept?.oriented(plan.reversed)
        val legs = List((plan.points.size - 1).coerceAtLeast(0)) { i ->
            check()
            val k = Key(plan.points[i], plan.points[i + 1])
            val follow = plan.follows(i)
            original?.get(i, k.a, k.b, follow, plan.keptFollow)?.let { return@List it }
            if (!follow) return@List straight(k)
            val answer = synchronized(cache) { cache[k] }
            when {
                answer != null && now < answer.retryAt -> answer.leg
                resolve -> route(k)
                else -> { ready = false; answer?.leg ?: straight(k) }
            }
        }
        val loop = if (plan.straightMeasure && plan.points.size >= 4 && plan.points.first() == plan.points.last()) {
            // Larger rings can cost more than a frame to check for intersections.
            if (!resolve && plan.points.size > DrawnBoundary.LIMIT + 1) {
                ready = false
                null
            } else MeasuredLoop(plan.points)
        } else null
        return PlanPreview(legs, ready, roads = network != null, loop = loop)
    }

    fun known(plan: PlanDraft) = preview(plan, resolve = false)
    fun legs(plan: PlanDraft) = preview(plan, resolve = true).legs

    /** Cancel obsolete legs between calls. A new job can reuse any result the old one just finished. */
    suspend fun resolve(plan: PlanDraft): PlanPreview = routing.withLock {
        withContext(Dispatchers.IO) {
            Perf.span("plan.legs") { preview(plan, resolve = true) { ensureActive() } }
        }
    }
}

@Composable
fun rememberPreview(plan: PlanDraft, router: PlanLegs): PlanPreview {
    // Reset synchronously on a change of points. A previous preview must never be saved with new endpoints.
    var preview by remember(router, plan.points, plan.follow, plan.legModes, plan.kept, plan.reversed, plan.measuring) { mutableStateOf(router.known(plan)) }
    LaunchedEffect(router, plan.points, plan.follow, plan.legModes, plan.kept, plan.reversed, plan.measuring) {
        if (!preview.ready) preview = router.resolve(plan)
    }
    return preview
}
