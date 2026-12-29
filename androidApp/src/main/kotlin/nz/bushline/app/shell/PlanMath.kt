package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.search.Gazetteer
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LegRun
import nz.bushline.shared.plan.RunKind
import nz.bushline.shared.plan.LineGraph
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.Snappable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Glue between a draft on screen and the planner, library and follow engine. */
object PlanMath {
    /** Every DOC track part is a line a leg may follow; OSM paths join when the server ships a graph. */
    fun lines(doc: DocSnapshot?): List<Snappable> =
        doc?.tracks?.flatMap { t -> t.parts.mapIndexed { i, part -> Snappable("${t.id}#$i", t.name, part) } }.orEmpty()

    fun graph(doc: DocSnapshot?): LineGraph? = doc?.let { LineGraph(lines(it)) }

    /**
     * Keep the actual DOC line, including bends and loops. Routing between just the two ends
     * could instead give a shortcut or a zero-length route. Independent pieces must never be
     * joined across a gap. The longest is the same default as Follow without a current fix.
     */
    fun trackDraft(track: DocTrack): PlanDraft? {
        val part = track.parts.indices.filter { track.parts[it].size >= 2 }
            .maxByOrNull { Polyline.length(track.parts[it]) } ?: return null
        val line = track.parts[part]
        val length = Polyline.length(line)
        if (length <= 0) return null
        val grade = when (track.category) {
            "Route" -> 3
            "Easy access (wheelchair)", "Short walk", "Walking track", "Great walk/easy tramping track" -> 1
            else -> 2
        }
        val kind = if (grade == 3) RunKind.ROUTE else RunKind.FOOT_TRACK
        val closed = track.userStatus?.trim()?.uppercase() in setOf("CLSD", "CLOSED")
        val cuts = if (line.first() == line.last()) {
            var metres = 0.0
            var middle = 0
            while (middle < line.lastIndex - 1 && metres < length * 0.5) {
                metres += Geodesy.distance(line[middle], line[middle + 1])
                middle++
            }
            listOf(0, middle, line.lastIndex)
        } else listOf(0, line.lastIndex)
        val points = cuts.map(line::get)
        val legs = cuts.zipWithNext { start, end ->
            val vertices = line.subList(start, end + 1)
            Leg(LegMode.FOLLOWS_LINE, vertices.map(Pt::of), listOf("${track.id}#$part"),
                listOf(LegRun(0, kind.code, Polyline.length(vertices), track.name, grade, closed)))
        }
        return PlanDraft(name = track.name, points = points, kept = OriginalLegs(points, legs), sourceTrack = track.id)
    }

    /**
     * Keep the published pieces in file order. DOC walks can contain branches and ferries.
     * Even two pieces meeting at one vertex need a break. It might be a fork.
     * The immutable original can be extended on the path network like any other route.
     */
    fun guideRoute(ref: GuideRef, lines: List<List<LatLon>>, now: Long = System.currentTimeMillis()): SavedRoute {
        val legs = ArrayList<Leg>()
        val ends = ArrayList<Pt>()
        for (line in lines) {
            if (line.size < 2) continue
            val points = line.map(Pt::of)
            ends.lastOrNull()?.let { legs += Leg(LegMode.STRAIGHT, listOf(it, points.first())) }
            ends += points.first()
            legs += Leg(LegMode.IMPORTED, points)
            ends += points.last()
        }
        require(legs.isNotEmpty())
        return SavedRoute(UUID.randomUUID().toString(), ref.name, ends, legs, now, now, follow = true, guideId = ref.id)
    }

    /** A draft for editing [r]: its waypoints, its follow choice, and its legs as they were saved. */
    fun editDraft(r: SavedRoute): PlanDraft {
        require(r.archive == null) { "Open the full route before editing" }
        val pts = r.waypoints.map { it.latLon }
        val follow = r.follow ?: r.legs.any { it.mode == LegMode.FOLLOWS_LINE }
        val kept = if (r.legs.size == pts.size - 1) OriginalLegs(pts, r.legs, r.legModes) else null
        return PlanDraft(routeId = r.id, name = r.name, points = pts, follow = follow, kept = kept, keptFollow = follow,
            baseUpdated = r.updatedMillis, legModes = r.legModes, pointNames = r.pointNames.filterKeys { it in pts.indices })
            .let { it.copy(opened = it) }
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
        !plan.snapForEdit() -> hut ?: at
        hut != null -> RoutePlanner.snap(hut, near(hut, HUT_SNAP_METRES), HUT_SNAP_METRES)
        else -> RoutePlanner.snap(at, near(at, RoutePlanner.SNAP_METRES))
    }

    /** [place] over the walking network: a tapped hut or campsite, else the tap, moved onto the nearest line within reach. */
    fun placeOnNetwork(at: LatLon, hut: LatLon?, snap: (LatLon, Double) -> LatLon): LatLon =
        if (hut != null) snap(hut, HUT_SNAP_METRES) else snap(at, RoutePlanner.SNAP_METRES)

    fun save(plan: PlanDraft, legs: List<Leg>, doc: DocSnapshot?, now: Long = System.currentTimeMillis(), existing: SavedRoute? = null, places: Gazetteer? = null) = SavedRoute(
        id = existing?.id ?: plan.routeId ?: UUID.randomUUID().toString(),
        name = plan.name.ifBlank { existing?.name ?: autoName(plan.points, doc, now, plan.pointNames, places) },
        waypoints = plan.points.map(Pt::of),
        legs = legs,
        createdMillis = existing?.createdMillis ?: now,
        updatedMillis = maxOf(now, (plan.baseUpdated ?: 0) + 1),
        imported = existing?.imported,
        guideId = existing?.guideId,
        pointNames = plan.pointNames,
        legModes = plan.legModes,
        follow = plan.follow.takeIf { it != legs.any { leg -> leg.mode == LegMode.FOLLOWS_LINE } },
    )

    /** "Anchorage Hut to Pitt Head Track", from the nearest named things at each end; a date otherwise. */
    fun autoName(points: List<LatLon>, doc: DocSnapshot?, now: Long, names: Map<Int, String> = emptyMap(), places: Gazetteer? = null): String {
        val a = names[0] ?: points.firstOrNull()?.let { near(it, doc, places) }
        val b = points.lastOrNull()?.takeIf { points.size > 1 }?.let { names[points.lastIndex] ?: near(it, doc, places) }
        return when {
            a != null && b != null && a != b -> "$a to $b"
            a != null -> "Near $a"
            b != null -> "To $b"
            else -> "Route, " + DateTimeFormatter.ofPattern("d MMM").format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
        }
    }

    private fun near(p: LatLon, doc: DocSnapshot?, places: Gazetteer?): String? {
        val near = doc?.near(p, 300.0, 20).orEmpty()
        return near.firstOrNull { it.kind != DocKind.Track }?.name
            ?: near.firstOrNull { it.kind == DocKind.Track && it.distance < 60 }?.name
            ?: places?.nearby(p, 550.0, 1)?.firstOrNull()?.place?.name
    }

    /** Points that end an imported leg; removing one would replace that line with a straight one. */
    fun pinned(plan: PlanDraft): Set<Int> = plan.kept?.pinned.orEmpty()
}
