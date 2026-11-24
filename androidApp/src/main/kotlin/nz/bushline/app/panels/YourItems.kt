package nz.bushline.app.panels

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ListSort
import nz.bushline.app.shell.YourKind
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.Snappable
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One row of the user's own things, whatever kind it is. */
data class YourItem(
    val route: Route,
    val kind: YourKind,
    val id: String,
    val title: String,
    val detail: String,
    val figure: String?,
    val icon: ImageVector,
    val tint: Color,
    val ink: Color,
    val sortKey: Long,
    val bounds: BoundingBox?,
    val point: LatLon?,
    /** The parts of a route or walk, split where it has gaps. */
    val lines: List<List<LatLon>> = emptyList(),
    /** Length of a route or walk, for totals. */
    val metres: Double = 0.0,
) {
    fun frame(actions: ShellActions) {
        bounds?.let(actions.frame) ?: point?.let { actions.command(MapCommand.CenterOn(it.lat, it.lon)) }
    }

    /** Metres from [from] to the item itself: the point, or the nearest place on the line. */
    fun distanceFrom(from: LatLon): Double? = point?.let { Geodesy.distance(from, it) }
        ?: lines.mapNotNull { part ->
            if (part.size == 1) Geodesy.distance(from, part[0]) else RoutePlanner.project(from, Snappable("", "", part))?.offset
        }.minOrNull()

    /** Never more than [distanceFrom], and cheap: the distance to the item's box. */
    fun boxDistanceFrom(from: LatLon): Double? = point?.let { Geodesy.distance(from, it) }
        ?: bounds?.let { b -> Geodesy.distance(from, LatLon(from.lat.coerceIn(b.south, b.north), from.lon.coerceIn(b.west, b.east))) }
}

/** Built once per library change; nothing here depends on where the map is. */
fun yourItems(live: LiveUi, kinds: Collection<YourKind> = YourKind.entries): List<YourItem> {
    val y = live.yours
    val routes = if (YourKind.Routes in kinds) y.routes.map { routeItem(it) } else emptyList()
    val places = if (YourKind.Places in kinds) y.places.map { p ->
        val at = p.at.latLon
        YourItem(Route.Place(p.id), YourKind.Places, p.id, p.name, "Saved ${Formats.day(p.createdMillis)}", null, Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk, p.createdMillis, null, at)
    } else emptyList()
    val walks = if (YourKind.Walks in kinds) live.walks.map { walkItem(it) } else emptyList()
    return (routes + places + walks).sortedByDescending { it.sortKey }
}

fun routeItem(r: SavedRoute) = YourItem(
    Route.SavedRoute(r.id), YourKind.Routes, r.id, r.name, routeFacts(r), Units.distance(r.length), Icons.Route, Alidade.Tint, Alidade.Ink,
    r.updatedMillis, r.bounds, null, lines(r), r.length,
)

/** A route's line in parts split at imported gaps; the usual single part reuses the route's cached line. */
private fun lines(r: SavedRoute): List<List<LatLon>> {
    val parts = RoutePlanner.parts(r.legs)
    return if (parts.size <= 1) listOf(r.line) else parts.map { RoutePlanner.line(it) }.filter { it.isNotEmpty() }
}

fun walkItem(w: RecordingSummary): YourItem {
    val parts = w.runs.map { run -> run.map { it.at } }
    val metres = w.distance
    return YourItem(
        Route.Recording(w.id), YourKind.Walks, w.id, w.title, Formats.day(w.startedMillis) + " · " + Formats.duration(w.endedMillis - w.startedMillis),
        Units.distance(metres), Icons.Walk, Alidade.FixTint, Alidade.Fix, w.startedMillis, BoundingBox.around(parts.flatten()), null, parts, metres,
    )
}

/**
 * Metres from [centre] to each item, worked out once per map position. Lines are measured exactly, except
 * beyond [exactWithin] when their box is small next to that distance; then the box is within a tenth.
 */
fun distances(items: List<YourItem>, centre: LatLon?, exactWithin: Double = 25_000.0): Map<String, Double> {
    centre ?: return emptyMap()
    return items.mapNotNull { i ->
        val box = i.boxDistanceFrom(centre) ?: return@mapNotNull null
        val small = i.bounds?.let { b -> Geodesy.distance(LatLon(b.south, b.west), LatLon(b.north, b.east)) < box / 10 } ?: true
        i.id to (if (i.point != null || (box > exactWithin && small)) box else i.distanceFrom(centre) ?: box)
    }.toMap()
}

/** Places carry how far and which way they are from the map centre as their figure. */
fun withBearings(items: List<YourItem>, centre: LatLon?): List<YourItem> =
    if (centre == null) items else items.map { i -> i.point?.let { i.copy(figure = Geo.away(centre, it)) } ?: i }

/** Library lists: matching [query] by name, newest first or nearest first by [near] (newest breaking ties). */
fun arrange(items: List<YourItem>, query: String, sort: ListSort, near: Map<String, Double>): List<YourItem> {
    val q = query.trim()
    val found = if (q.isEmpty()) items else items.filter { it.title.contains(q, ignoreCase = true) }
    val recent = found.sortedByDescending { it.sortKey }
    if (sort == ListSort.Recent || near.isEmpty()) return recent
    return recent.sortedBy { near[it.id] ?: Double.MAX_VALUE }
}

/**
 * Home's short list: what is around the map first, nearest first, then the most recent of the rest.
 * The full lists with search and sorting live in the Library.
 */
fun quickYours(items: List<YourItem>, near: Map<String, Double>, limit: Int = 5, nearMetres: Double = 25_000.0): List<YourItem> {
    val recent = items.sortedByDescending { it.sortKey }
    val close = recent.filter { (near[it.id] ?: Double.MAX_VALUE) <= nearMetres }.sortedBy { near[it.id] }
    return (close + recent.filterNot { it in close }).take(limit)
}

fun routeFacts(r: SavedRoute): String = listOfNotNull(
    if (r.imported != null) "from GPX" else "${r.waypoints.size} points",
    when {
        r.legs.isEmpty() || r.legs.any { it.mode == nz.bushline.shared.plan.LegMode.IMPORTED } -> null
        r.followedShare <= 0.005 -> "cross-country"
        // Routes the walking network did not route followed DOC's tracks alone.
        else -> nz.bushline.app.shell.LegText.share(r.legs)
            ?: if (r.followedShare >= 0.995) "all on tracks" else "${(r.followedShare * 100).roundToInt()}% on tracks"
    },
).joinToString(" · ")

fun grid(p: LatLon): String = Nztm.forward(p).let { "E ${it.easting.roundToLong()}  N ${it.northing.roundToLong()}" }

object Formats {
    private fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    fun day(millis: Long): String = DateTimeFormatter.ofPattern("EEE d MMM").format(at(millis))
    fun time(millis: Long): String = DateTimeFormatter.ofPattern("d MMM, HH:mm").format(at(millis))
    fun duration(ms: Long): String {
        val min = (ms / 60_000).coerceAtLeast(0)
        return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }
}
