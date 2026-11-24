package nz.bushline.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LineGraph
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.Snappable
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.TrackVertex
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Glue between a draft on screen and the planner, library and follow engine. */
object PlanMath {
    /** Every DOC track part is a line a leg may follow; OSM paths join when the server ships a graph. */
    fun lines(doc: DocSnapshot?): List<Snappable> =
        doc?.tracks?.flatMap { t -> t.parts.mapIndexed { i, part -> Snappable("${t.id}#$i", t.name, part) } }.orEmpty()

    private var cached: Pair<DocSnapshot, LineGraph>? = null

    /**
     * Built once per snapshot; junction search is the only part that grows with the data. Asking with no
     * snapshot, as the map does whenever no plan is open, lets the graph go: the national one held about
     * 33 MB of Java heap after its plan closed (emulator); rebuilding took 0.9–1.5 s on the emulator.
     */
    @Synchronized fun graph(doc: DocSnapshot?): LineGraph? {
        if (doc == null) { cached = null; PlanLegs.forget(); return null }
        cached?.takeIf { it.first === doc }?.let { return it.second }
        return LineGraph(lines(doc)).also { cached = doc to it }
    }

    /** The graph for [doc], built off the main thread: national tracks took 0.9–1.5 s on the emulator. */
    @Composable
    fun rememberGraph(doc: DocSnapshot?): State<LineGraph?> = produceState(cached?.takeIf { it.first === doc }?.second, doc) {
        value = withContext(Dispatchers.Default) { graph(doc) }
    }

    /** Saved legs are reused as drawn, so editing on a map without those tracks never rewrites them. */
    fun legs(plan: PlanDraft, graph: LineGraph?): List<Leg> = PlanLegs.legs(plan, graph)

    /** A draft for editing [r]: its waypoints, its follow choice, and its legs as they were saved. */
    fun editDraft(r: SavedRoute): PlanDraft {
        val pts = r.waypoints.map { it.latLon }
        val follow = r.legs.any { it.mode == nz.bushline.shared.plan.LegMode.FOLLOWS_LINE }
        val kept = if (r.legs.size == pts.size - 1) pts.zipWithNext().zip(r.legs).toMap() else emptyMap()
        return PlanDraft(routeId = r.id, name = r.name, points = pts, follow = follow, kept = kept, keptFollow = follow)
    }

    /**
     * "Anchorage Access Tracks, Observation Beach Track" for the lines a leg follows, by track ID
     * ("<track id>#<part>"), so showing a saved route never builds the national graph.
     */
    fun along(ids: List<String>, doc: DocSnapshot?): String =
        ids.mapNotNull { id -> doc?.track(id.substringBeforeLast('#'))?.name }.distinct().joinToString(", ").ifEmpty { "tracks" }

    /**
     * Huts and campsites often stand off the track that reaches them, beyond the 35 m a plain tap snaps
     * across: of the 734 national huts with a track within about a kilometre, 69% are within 35 m of
     * one and 81% within 75 m, after which the distances trail off with no natural break.
     */
    const val HUT_SNAP_METRES = 75.0

    /**
     * Where a tap lands. When following, a tap moves onto a nearby line, and a tapped hut or campsite onto
     * the nearest track point within [HUT_SNAP_METRES], so the leg follows the track; the hut still names
     * the route. Otherwise exactly where tapped, or on the hut. [near] lists the lines within a radius.
     */
    fun place(at: LatLon, plan: PlanDraft, near: (LatLon, Double) -> List<Snappable>, hut: LatLon? = null): LatLon = when {
        !plan.follow -> hut ?: at
        hut != null -> RoutePlanner.snap(hut, near(hut, HUT_SNAP_METRES), HUT_SNAP_METRES)
        else -> RoutePlanner.snap(at, near(at, RoutePlanner.SNAP_METRES))
    }

    /** [place] over the walking network: a tapped hut or campsite, else the tap, moved onto the nearest line within reach. */
    fun placeOnNetwork(at: LatLon, hut: LatLon?, snap: (LatLon, Double) -> LatLon): LatLon =
        if (hut != null) snap(hut, HUT_SNAP_METRES) else snap(at, RoutePlanner.SNAP_METRES)

    fun save(plan: PlanDraft, legs: List<Leg>, doc: DocSnapshot?, now: Long = System.currentTimeMillis(), existing: SavedRoute? = null) = SavedRoute(
        id = existing?.id ?: plan.routeId ?: UUID.randomUUID().toString(),
        name = plan.name.ifBlank { existing?.name ?: autoName(plan.points, doc, now) },
        waypoints = plan.points.map(Pt::of),
        legs = legs,
        createdMillis = existing?.createdMillis ?: now,
        updatedMillis = now,
        imported = existing?.imported,
    )

    /** "Anchorage Hut to Pitt Head Track", from the nearest named things at each end; a date otherwise. */
    fun autoName(points: List<LatLon>, doc: DocSnapshot?, now: Long): String {
        val a = points.firstOrNull()?.let { near(it, doc) }
        val b = points.lastOrNull()?.takeIf { points.size > 1 }?.let { near(it, doc) }
        return when {
            a != null && b != null && a != b -> "$a to $b"
            a != null -> "Near $a"
            else -> "Route, " + DateTimeFormatter.ofPattern("d MMM").format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
        }
    }

    private fun near(p: LatLon, doc: DocSnapshot?): String? {
        val near = doc?.near(p, 300.0, 20).orEmpty()
        return near.firstOrNull { it.kind != DocKind.Track }?.name ?: near.firstOrNull { it.kind == DocKind.Track && it.distance < 60 }?.name
    }

    /** Points that end an imported leg; removing one would replace that line with a straight one. */
    fun pinned(plan: PlanDraft): Set<Int> = plan.points.indices.filter { i ->
        val p = plan.points
        (i > 0 && plan.kept[p[i - 1] to p[i]]?.mode == nz.bushline.shared.plan.LegMode.IMPORTED) ||
            (i < p.lastIndex && plan.kept[p[i] to p[i + 1]]?.mode == nz.bushline.shared.plan.LegMode.IMPORTED)
    }.toSet()

    private const val END_METRES = 50.0

    /** Vertices one followed section may carry; the recording journal holds the section in one record. */
    const val FOLLOW_VERTICES = 20_000

    /**
     * A saved route as one continuous section, so the same follow engine guides it. A route with gaps
     * (from an imported file) is followed one part at a time, the part nearest [near]: a gap is never a path.
     */
    fun section(r: SavedRoute, near: LatLon? = null): SectionDefinition? {
        val parts = RoutePlanner.parts(r.legs).map { RoutePlanner.line(it) }.filter { it.size >= 2 }
        val nearest = if (near == null || parts.size <= 1) 0 else parts.indices.minBy { nz.bushline.shared.geo.Polyline.distanceTo(near, parts[it]) }
        // At the end of one part (and not also at its start, as on a loop) the walker is starting the next.
        val done = near != null && nearest < parts.lastIndex && Geodesy.distance(near, parts[nearest].last()) < END_METRES &&
            Geodesy.distance(near, parts[nearest].first()) >= END_METRES
        val i = if (done) nearest + 1 else nearest
        val pts = densify(RoutePlanner.simplify(parts.getOrNull(i) ?: return null, FOLLOW_VERTICES))
        val v = pts.map { TrackVertex(it.lat, it.lon) }
        val length = nz.bushline.shared.geo.Polyline.length(pts)
        return SectionDefinition("route:${r.id}", r.updatedMillis.toString(), if (parts.size == 1) "whole" else "part-${i + 1}", v, 0.0, length)
    }

    /** The follow engine refuses segments over 20 km; split long straight legs evenly. */
    private fun densify(pts: List<LatLon>): List<LatLon> = buildList {
        pts.zipWithNext().forEach { (a, b) ->
            add(a)
            val n = (Geodesy.distance(a, b) / 10_000).toInt()
            for (i in 1..n) add(LatLon(a.lat + (b.lat - a.lat) * i / (n + 1), a.lon + (b.lon - a.lon) * i / (n + 1)))
        }
        pts.lastOrNull()?.let(::add)
    }
}
