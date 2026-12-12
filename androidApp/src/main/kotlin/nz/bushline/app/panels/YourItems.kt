package nz.bushline.app.panels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.shared.search.searchKey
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
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
    val note: String = "",
) {
    internal val titleKey by lazy { searchKey(title) }
    internal val noteKey by lazy { if (note.isEmpty()) "" else searchKey(note) }

    fun frame(actions: ShellActions) {
        bounds?.let(actions.frame) ?: point?.let { actions.command(MapCommand.CenterOn(it.lat, it.lon)) }
    }

    /** Metres from [from] to the item itself: the point, or the nearest place on the line. */
    fun distanceFrom(from: LatLon): Double? = point?.let { Geodesy.distance(from, it) }
        ?: Polyline.projectParts(from, lines)?.distance

    /** Never more than [distanceFrom], and cheap: the distance to the item's box. */
    fun boxDistanceFrom(from: LatLon): Double? = point?.let { Geodesy.distance(from, it) }
        ?: bounds?.let { b -> Geodesy.distance(from, LatLon(from.lat.coerceIn(b.south, b.north), from.lon.coerceIn(b.west, b.east))) }
}

/** Small libraries update synchronously. For a large import, publish only the result for the
 * current revision and query. Changing location must never reformat every place in a list. */
@Composable
internal fun <T : Any> libraryResult(background: Boolean, vararg keys: Any?, work: () -> T): T? {
    if (!background) return remember(*keys) { work() }
    val request = remember(*keys) { Any() }
    val result by produceState<Pair<Any, T>?>(null, request) {
        value = request to withContext(Dispatchers.Default) { work() }
    }
    return result?.takeIf { it.first === request }?.second
}

internal const val LARGE_LIBRARY = 48

internal fun LiveUi.itemCount(kind: YourKind? = null): Int = when (kind) {
    YourKind.Routes -> yours.routes.size
    YourKind.Places -> yours.places.size
    YourKind.Walks -> walks.size
    null -> yours.routes.size + yours.places.size + walks.size
}

@Composable
internal fun rememberYourItems(live: LiveUi, kind: YourKind? = null): List<YourItem>? =
    libraryResult(live.itemCount(kind) > LARGE_LIBRARY, live.yours, live.walks, kind) {
        yourItems(live, if (kind == null) YourKind.entries else listOf(kind))
    }

/** Built once per library change; nothing here depends on where the map is. */
fun yourItems(live: LiveUi, kinds: Collection<YourKind> = YourKind.entries): List<YourItem> {
    val y = live.yours
    val routes = if (YourKind.Routes in kinds) y.routes.map { routeItem(it) } else emptyList()
    val places = if (YourKind.Places in kinds) y.places.map { p ->
        val at = p.at.latLon
        YourItem(Route.Place(p.id), YourKind.Places, p.id, p.name, "Saved ${Formats.day(p.createdMillis)}", null, Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk, p.createdMillis, null, at, note = p.note)
    } else emptyList()
    val walks = if (YourKind.Walks in kinds) live.walks.map { walkItem(it) } else emptyList()
    return (routes + places + walks).sortedByDescending { it.sortKey }
}

fun routeItem(r: SavedRoute) = YourItem(
    Route.SavedRoute(r.id), YourKind.Routes, r.id, r.name, "", Units.distance(r.length), Icons.Route, Alidade.Tint, Alidade.Ink,
    r.updatedMillis, r.bounds, null, lines(r), r.length,
)

/** A route's line in parts split at imported gaps; the usual single part reuses the route's cached line. */
private fun lines(r: SavedRoute): List<List<LatLon>> {
    r.archive?.let { a -> return a.outline.map { part -> part.map { it.latLon } } }
    return r.parts
}

fun walkItem(w: RecordingSummary): YourItem {
    val metres = w.distance
    return YourItem(
        Route.Recording(w.id), YourKind.Walks, w.id, w.title, Formats.day(w.startedMillis) + " · " + Formats.duration(w.endedMillis - w.startedMillis),
        Units.distance(metres), Icons.Walk, Alidade.FixTint, Alidade.Fix, w.startedMillis, w.bounds, null, w.index?.outline ?: w.lines, metres,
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

fun YourItem.matches(key: String): Boolean =
    key in titleKey || key in noteKey

/** Top saved search results. Exact and prefix names come first, then other names, then notes.
 * Keep only five candidates, use distance to break ties and retain the recent order on equal scores. */
internal fun matchingItems(items: List<YourItem>, query: String, centre: LatLon?, limit: Int = 5): List<YourItem> {
    val key = searchKey(query)
    if (limit <= 0 || (key.isEmpty() && query.isNotBlank())) return emptyList()
    data class Candidate(val item: YourItem, val rank: Int, val distance: Double)
    val best = mutableListOf<Candidate>()
    for (item in items) {
        val rank = when {
            key.isEmpty() || key == item.titleKey -> 0
            item.titleKey.startsWith(key) -> 1
            key in item.titleKey -> 2
            key in item.noteKey -> 3
            else -> continue
        }
        if (best.size == limit && best.last().rank < rank) continue
        val distance = centre?.let(item::boxDistanceFrom) ?: Double.MAX_VALUE
        val before = best.indexOfFirst { rank < it.rank || (rank == it.rank && distance < it.distance) }
        if (before < 0 && best.size == limit) continue
        if (best.size == limit) best.removeAt(best.lastIndex)
        best.add(if (before < 0) best.size else before, Candidate(item, rank, distance))
    }
    return withBearings(best.map { it.item }, centre)
}

/** Library lists: matching [query] by name or note, newest first or nearest first by [near] (newest breaking ties). */
fun arrange(items: List<YourItem>, query: String, sort: ListSort, near: Map<String, Double>): List<YourItem> {
    val q = searchKey(query)
    val found = if (q.isEmpty()) items else items.filter { it.matches(q) }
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
    if (close.size >= limit) return close.take(limit)
    return close + recent.asSequence().filterNot { it in close }.take(limit - close.size).toList()
}

fun grid(p: LatLon): String = if (p !in Nztm.mapRegion) Units.latLon(p.lat, p.lon) else Nztm.forward(p).let { "E ${it.easting.roundToLong()}  N ${it.northing.roundToLong()}" }

object Formats {
    private val dayPattern = DateTimeFormatter.ofPattern("EEE d MMM")
    private val timePattern = DateTimeFormatter.ofPattern("d MMM, HH:mm")
    private fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    fun day(millis: Long): String = dayPattern.format(at(millis))
    fun time(millis: Long): String = timePattern.format(at(millis))
    fun duration(ms: Long): String {
        val min = (ms / 60_000).coerceAtLeast(0)
        return if (min == 0L) "${(ms / 1000).coerceAtLeast(0)} s" else if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }
}
