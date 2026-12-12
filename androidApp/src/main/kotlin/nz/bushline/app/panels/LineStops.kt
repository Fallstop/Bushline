package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.isCampsite
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.LineStop

/** Nearest approach is a distance along the map line. It doesn't imply a path to the hut. */
@Composable
internal fun ColumnScope.LineStops(
    parts: List<List<LatLon>>, doc: DocSnapshot?, actions: ShellActions, guide: DocGuide?, fallback: LatLon? = null,
) {
    if (doc == null) return
    val result = remember(parts, doc) { mutableStateOf<List<LineStop<DocHut>>?>(null) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) { doc.stops.along(parts, 400.0) }
    }
    val stops = result.value ?: return
    if (stops.isEmpty()) {
        if (fallback != null) NearbyList(fallback, doc, actions, points = true, title = "Near the walk pin")
        return
    }
    Section("Huts and campsites")
    Note("Distances follow the route. The gap to each stop is straight across. Check access.")
    var count by rememberSaveable { mutableIntStateOf(4) }
    val shown = minOf(stops.size, count)
    for (i in 0 until shown) {
        val stop = stops[i]
        val place = stop.place
        val kind = if (doc.isCampsite(place)) DocKind.Campsite else DocKind.Hut
        val piece = if (parts.size == 1) kind.label else "Piece ${stop.piece + 1}"
        val alerts = guide?.alerts(place.id)?.alerts?.size ?: 0
        ListRow(place.name, "$piece · ${Units.distance(stop.offset)} away", Units.distance(stop.along), onClick = {
            actions.update { it.open(Route.Hut(place.id), linked = true) }
            actions.command(MapCommand.CenterOn(place.position.lat, place.position.lon, 15.0))
        }, leading = { KindMark(kind, alerts) }, divider = i != stops.lastIndex)
    }
    if (shown < stops.size) {
        val next = minOf(12, stops.size - shown)
        ListRow("Show $next more", null, "$shown of ${stops.size}", onClick = { count += next },
            leading = { Mark(Icons.More, Alidade.Ink) }, divider = false)
    }
}
