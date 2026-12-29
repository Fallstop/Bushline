package nz.bushline.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

fun statusAction(a: StatusAction, actions: ShellActions, zoom: Double? = null): () -> Unit = when (a) {
    StatusAction.Wider -> { {
        val current = zoom ?: 14.0
        actions.command(MapCommand.ZoomBy((StatusText.widerZoom(current) - current).coerceAtMost(-0.5)))
    } }
    StatusAction.ShowNZ -> { {
        actions.update { if (it.route.isThing && !it.planning) it.home() else it }
        actions.frame(nz.bushline.app.map.MapCamera.MAINLAND)
    } }
    StatusAction.OfflineMaps -> { { actions.update { it.open(Route.Offline) } } }
    StatusAction.Retry -> actions.live.refreshMap
    StatusAction.AllowLocation, StatusAction.AllowPrecise -> actions.live.requestPosition
    StatusAction.LocationSettings -> actions.live.openLocationSettings
    StatusAction.AppSettings -> actions.live.openAppSettings
    StatusAction.InternetSettings -> actions.live.openInternetSettings
}

/**
 * A slip of paper under the instrument row that says, in one sentence, why the map or your position
 * is not what you might expect: offline, the server not answering, or location not ready. Nothing is
 * shown when all is well, so it never becomes chrome to manage.
 */
@Composable
fun MapStatusSlip(state: ShellState, live: LiveUi, actions: ShellActions, modifier: Modifier = Modifier) {
    val searching = state.locate && live.location.fix == null
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(searching) { slow = false; if (searching) { delay(StatusText.SLOW_FIX_SECONDS * 1000); slow = true } }
    val detail = if (state.basemap == Basemap.Aerial) nz.bushline.app.topo.TopoDetail.Normal else state.topoDetail
    val status = StatusText.line(state.locate, live, hasMap = live.release != null, slowFix = slow, detail = detail, map = state.basemap.label)
        ?: StatusText.overview(live, state.camera?.zoom)
    val outside = state.camera?.target?.let { p ->
        p !in nz.bushline.shared.geo.Nztm.mapRegion && live.release?.indices?.none {
            val b = it.layer.bounds
            p.lon in b.west..b.east && p.lat in b.south..b.north
        } == true
    } == true
    val line = if (outside && (status == null || status.action == StatusAction.OfflineMaps))
        StatusLine("Outside map coverage", StatusAction.ShowNZ) else status ?: return
    val shape = RoundedCornerShape(12.dp)
    // Keep the persistent offline indicator small. Its full explanation remains available to screen readers.
    val quiet = line.action == StatusAction.OfflineMaps
    Row(
        modifier.widthIn(max = 460.dp).floating(shape).border(1.dp, Alidade.Ink.copy(alpha = 0.10f), shape).clip(shape)
            .then(if (quiet) Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "show offline maps", onClick = statusAction(line.action, actions)) else Modifier)
            .padding(start = 12.dp, end = if (quiet || line.action == null) 8.dp else 0.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; contentDescription = line.speech }.testTag("map-status"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = when (line.action) {
            StatusAction.OfflineMaps, StatusAction.InternetSettings, StatusAction.Retry -> Icons.NoSignal
            StatusAction.ShowNZ, StatusAction.Wider -> Icons.Map
            null -> if (live.overviewOnly || detail == nz.bushline.app.topo.TopoDetail.Reduced) Icons.Map else Icons.Locate
            else -> Icons.Locate
        }
        Icon(icon, null, tint = if (line.alert) Alidade.MarkerInk else Alidade.Ink2, modifier = Modifier.size(16.dp))
        Text(if (quiet) "Offline" else line.text, style = Type.small.copy(color = Alidade.Ink), modifier = Modifier.weight(1f, fill = false)
            .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp).semantics { hideFromAccessibility() })
        if (quiet) Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.size(16.dp))
        else line.action?.let { a ->
            Text(a.label, style = Type.label.copy(color = if (line.alert) Alidade.MarkerInk else Alidade.Ink),
                modifier = Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = statusAction(a, actions, state.camera?.zoom))
                    .wrapContentHeight().padding(horizontal = 12.dp).testTag("map-status-action"))
        }
    }
}
