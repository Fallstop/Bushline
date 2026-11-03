package nz.bushline.app.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.YourKind
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

/**
 * The Library: everything you own, each kind opening to a list you can manage, then the maps you
 * keep. Utilities and legal text sit below in a quieter section.
 */
@Composable
fun ColumnScope.LibraryPage(actions: ShellActions, live: LiveUi, nav: PageNav) {
    val offline by offlineAreas().state.collectAsStateWithLifecycle()
    val y = live.yours
    val open = { r: Route -> actions.update { it.open(r) } }
    val list = { k: YourKind -> actions.update { it.showYours(k) } }
    val walked = remember(live.walks) { live.walks.sumOf { it.distance } }
    PeekArea { Header("Library", "Kept on this phone, ready without signal", nav) }
    Section("Yours")
    Shelf(Icons.Route, Alidade.Tint, Alidade.Ink, "Routes", y.routes.size,
        if (y.routes.isEmpty()) "Plan one on the map" else "${Units.distance(y.routes.sumOf { it.length })} planned", "shelf-routes") { list(YourKind.Routes) }
    Shelf(Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk, "Places", y.places.size,
        y.places.maxByOrNull { it.createdMillis }?.let { "Newest: ${it.name}" } ?: "Long-press the map to drop a pin", "shelf-places") { list(YourKind.Places) }
    Shelf(Icons.Walk, Alidade.FixTint, Alidade.Fix, "Walks", live.walks.size,
        if (live.walks.isEmpty()) "Recorded when you follow a route" else "${Units.distance(walked)} walked", "shelf-walks",
        last = true) { list(YourKind.Walks) }
    Section("Maps")
    val shown = y.layers.count { it.visible }
    Shelf(Icons.Layers, Alidade.Tint, Alidade.Ink, "Your layers", y.layers.size, when {
        y.layers.isEmpty() -> "Tile services and pictures of maps"
        shown == 0 -> "None shown on the map"
        else -> "$shown shown on the map"
    }, "shelf-layers") { open(Route.YourLayers) }
    val areas = offline.installed.size
    Shelf(Icons.Pack, Alidade.Tint, Alidade.Ink, "Offline maps", areas, when {
        offline.busy -> "Downloading…"
        areas == 0 -> "Download areas to use without signal"
        else -> "${Units.bytes(offline.installedBytes)} on this phone"
    }, "shelf-offline", last = true) { open(Route.Offline) }
    Spacer(Modifier.height(22.dp))
    HorizontalDivider(color = Alidade.Line)
    Quiet("Position & satellites", LiveText.position(live).description) { open(Route.Position) }
    Quiet("About Bushline", "Map sources, licences, open-source notices and version") { open(Route.About) }
}

@Composable
private fun Shelf(icon: ImageVector, tint: Color, ink: Color, title: String, count: Int, detail: String, tag: String, last: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        Mark(icon, tint, ink)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = Type.label)
            Text(detail, style = Type.small, maxLines = if (largeText()) 3 else 1, overflow = TextOverflow.Ellipsis)
        }
        if (count > 0) Text("$count", style = Type.readout.copy(color = Alidade.Ink2), modifier = Modifier.padding(horizontal = 8.dp))
        Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp))
    }
    if (!last) HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = 44.dp))
}

/** Utilities: plain text, no mark, so they don't compete with your own things. */
@Composable
private fun Quiet(title: String, detail: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.body.copy(color = Alidade.Ink))
            Text(detail, style = Type.small, maxLines = if (largeText()) 3 else 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Next, null, tint = Alidade.Line, modifier = Modifier.size(16.dp))
    }
}
