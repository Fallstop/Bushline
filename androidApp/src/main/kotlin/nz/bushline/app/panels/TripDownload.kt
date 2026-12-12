package nz.bushline.app.panels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.offline.around
import nz.bushline.app.offline.OfflineAreas
import nz.bushline.app.offline.tripArea
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Icons
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon

/** Opens a quote, never a transfer. Back goes to the route or place the person came from. */
suspend fun openTripMap(
    name: String, box: BoundingBox, offline: OfflineAreas, actions: ShellActions, lines: (() -> List<List<LatLon>>)? = null,
) {
    val base = tripArea(name, box) ?: downloadDraft(Basemap.Topo).copy(name = name)
    val draft = if (lines == null) base else withContext(Dispatchers.IO) { base.around(lines()) }
    offline.draft.value = draft
    actions.update { it.open(Route.NewArea) }
    draft.trip?.let { actions.command(MapCommand.Frame(it.west, it.south, it.east, it.north, download = true)) }
}

@Composable
fun TripDownload(name: String, box: BoundingBox?, actions: ShellActions, lines: (() -> List<List<LatLon>>)? = null) {
    val scope = rememberCoroutineScope()
    val offline = offlineAreas()
    if (box == null || !offline.configured || !box.intersects(nz.bushline.shared.geo.Nztm.mapRegion)) return
    ListRow("Download map", "Choose layers and check size", null,
        onClick = { scope.launch { openTripMap(name, box, offline, actions, lines) } },
        leading = { Mark(Icons.Download, nz.bushline.app.theme.Alidade.Ink) })
}

@Composable
fun TripDownload(name: String, at: LatLon, actions: ShellActions) =
    TripDownload(name, BoundingBox(at.lon, at.lat, at.lon, at.lat), actions)
