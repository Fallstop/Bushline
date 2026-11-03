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
    /** The parts of a route or walk; a walk's gaps stay gaps. */
    val lines: List<List<LatLon>> = emptyList(),
) {
    fun frame(actions: ShellActions) {
        bounds?.let(actions.frame) ?: point?.let { actions.command(MapCommand.CenterOn(it.lat, it.lon)) }
    }

    /** Metres from [from] to the item itself: the point, or the nearest place on the line. */
    fun distanceFrom(from: LatLon): Double? = point?.let { Geodesy.distance(from, it) }
        ?: lines.mapNotNull { part ->
            if (part.size == 1) Geodesy.distance(from, part[0]) else RoutePlanner.project(from, Snappable("", "", part))?.offset
        }.minOrNull()
}

fun yourItems(live: LiveUi, centre: LatLon?, kinds: Collection<YourKind> = YourKind.entries): List<YourItem> {
    val y = live.yours
    val routes = if (YourKind.Routes in kinds) y.routes.map { routeItem(it) } else emptyList()
    val places = if (YourKind.Places in kinds) y.places.map { p ->
        val at = p.at.latLon
        YourItem(Route.Place(p.id), YourKind.Places, p.id, p.name, grid(at), Geo.away(centre, at), Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk,
            p.createdMillis, null, at)
    } else emptyList()
    val walks = if (YourKind.Walks in kinds) live.walks.map { walkItem(it) } else emptyList()
    return (routes + places + walks).sortedByDescending { it.sortKey }
}

fun routeItem(r: SavedRoute) = YourItem(
    Route.SavedRoute(r.id), YourKind.Routes, r.id, r.name, routeFacts(r), Units.distance(r.length), Icons.Route, Alidade.Tint, Alidade.Ink,
    r.updatedMillis, r.bounds, null, listOf(r.line),
)

fun walkItem(w: RecordingSummary): YourItem {
    val parts = w.runs.map { run -> run.map { it.at } }
    return YourItem(
        Route.Recording(w.id), YourKind.Walks, w.id, w.title, Formats.day(w.startedMillis) + " · " + Formats.duration(w.endedMillis - w.startedMillis),
        Units.distance(w.distance), Icons.Walk, Alidade.FixTint, Alidade.Fix, w.startedMillis, BoundingBox.around(parts.flatten()), null, parts,
    )
}

/** Library lists: matching [query] by name, newest first or nearest [centre] first (newest breaking ties). */
fun arrange(items: List<YourItem>, query: String, sort: ListSort, centre: LatLon?): List<YourItem> {
    val q = query.trim()
    val found = if (q.isEmpty()) items else items.filter { it.title.contains(q, ignoreCase = true) }
    val recent = found.sortedByDescending { it.sortKey }
    if (sort == ListSort.Recent || centre == null) return recent
    return recent.map { it to (it.distanceFrom(centre) ?: Double.MAX_VALUE) }.sortedBy { it.second }.map { it.first }
}

/**
 * Home's short list: what is around the map first, nearest first, then the most recent of the rest.
 * The full lists with search and sorting live in the Library.
 */
fun quickYours(items: List<YourItem>, centre: LatLon?, limit: Int = 5, nearMetres: Double = 25_000.0): List<YourItem> {
    val recent = items.sortedByDescending { it.sortKey }
    val near = centre?.let { c -> recent.mapNotNull { i -> i.distanceFrom(c)?.takeIf { it <= nearMetres }?.let { i to it } }.sortedBy { it.second }.map { it.first } }.orEmpty()
    return (near + recent.filterNot { it in near }).take(limit)
}

fun routeFacts(r: SavedRoute): String = listOfNotNull(
    if (r.imported != null) "from GPX" else "${r.waypoints.size} points",
    when {
        r.legs.isEmpty() || r.legs.any { it.mode == nz.bushline.shared.plan.LegMode.IMPORTED } -> null
        r.followedShare >= 0.995 -> "all on tracks"
        r.followedShare <= 0.005 -> "cross-country"
        else -> "${(r.followedShare * 100).roundToInt()}% on tracks"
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
