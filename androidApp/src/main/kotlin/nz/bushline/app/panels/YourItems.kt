package nz.bushline.app.panels

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.YoursFilter
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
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
    val title: String,
    val detail: String,
    val figure: String?,
    val icon: ImageVector,
    val tint: Color,
    val ink: Color,
    val sortKey: Long,
    val bounds: BoundingBox?,
    val point: LatLon?,
) {
    fun frame(actions: ShellActions) {
        bounds?.let(actions.frame) ?: point?.let { actions.command(MapCommand.CenterOn(it.lat, it.lon)) }
    }
}

fun yourItems(filter: YoursFilter, live: LiveUi, centre: LatLon?): List<YourItem> {
    val y = live.yours
    val routes = if (filter == YoursFilter.All || filter == YoursFilter.Routes) y.routes.map { routeItem(it) } else emptyList()
    val places = if (filter == YoursFilter.All || filter == YoursFilter.Places) y.places.map { p ->
        val at = p.at.latLon
        YourItem(Route.Place(p.id), p.name, grid(at), Geo.away(centre, at), Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk, p.createdMillis, null, at)
    } else emptyList()
    val walks = if (filter == YoursFilter.All || filter == YoursFilter.Recordings) live.walks.map { walkItem(it) } else emptyList()
    return (routes + places + walks).sortedByDescending { it.sortKey }
}

fun routeItem(r: SavedRoute) = YourItem(
    Route.SavedRoute(r.id), r.name, routeFacts(r), Units.distance(r.length), Icons.Route, Alidade.Tint, Alidade.Ink,
    r.updatedMillis, BoundingBox.around(r.line), null,
)

fun walkItem(w: RecordingSummary) = YourItem(
    Route.Recording(w.id), w.title, Formats.day(w.startedMillis) + " · " + Formats.duration(w.endedMillis - w.startedMillis),
    Units.distance(w.distance), Icons.Walk, Alidade.FixTint, Alidade.Fix, w.startedMillis,
    BoundingBox.around(w.runs.flatten().map { it.at }), null,
)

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
