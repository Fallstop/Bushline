package nz.bushline.app.panels

import android.content.Intent
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.BushlineApplication
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.YourKind
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.watch.pebbleApp
import nz.bushline.shared.format.Units

/**
 * The Library: everything you own, each kind opening to a list you can manage, then the maps you
 * keep, then the app itself. GPX can contain both routes and places.
 */
@Composable
fun ColumnScope.LibraryPage(actions: ShellActions, live: LiveUi, nav: PageNav) {
    val offline by offlineAreas().state.collectAsStateWithLifecycle()
    val y = live.yours
    val open = { r: Route -> actions.update { it.open(r) } }
    val list = { k: YourKind -> actions.update { it.showYours(k) } }
    val picker = gpxPicker()
    PeekArea {
        BoxWithConstraints {
            val separate = maxWidth / LocalDensity.current.fontScale < 276.dp
            val import: @Composable () -> Unit = {
                ActionButton("Import GPX", ImportIcon, picker, Modifier.testTag("library-import"))
            }
            Column {
                Header("Library", null, nav, action = if (separate) null else import)
                if (separate) import()
            }
        }
    }
    live.libraryProblem?.let { Note(it) }
    Spacer(Modifier.height(10.dp))
    CountRow("Routes", y.routes.size, Icons.Route, Modifier.testTag("shelf-routes"), ink = Alidade.RouteInk) { list(YourKind.Routes) }
    CountRow("Places", y.places.size, Icons.Pin, Modifier.testTag("shelf-places"), ink = Alidade.MarkerInk) { list(YourKind.Places) }
    val canExport = y.routes.isNotEmpty() || y.places.isNotEmpty() || live.walks.any { it.fixCount > 0 }
    CountRow("Walks", live.walks.size, Icons.Walk, Modifier.testTag("shelf-walks"), ink = Alidade.Fix, divider = canExport) { list(YourKind.Walks) }
    if (canExport) CountRow("Export GPX files", null, Icons.Share, divider = false) { open(Route.ExportGpx) }
    Group()
    CountRow("Your layers", y.layers.size, Icons.Layers, Modifier.testTag("shelf-layers")) { open(Route.YourLayers) }
    CountRow("Offline maps", offline.installed.size, Icons.Download, Modifier.testTag("shelf-offline"),
        detail = offline.installedBytes.takeIf { it > 0 }?.let { "${Units.bytes(it)} on this phone" },
        alert = offlineAlert(offline), divider = false) { open(Route.Offline) }
    Group()
    CountRow("Your position", null, Icons.Locate) { open(Route.Position) }
    if (live.pebbleRefuses) PebbleRow()
    val updates = (LocalContext.current.applicationContext as BushlineApplication).graph.updates?.state?.collectAsStateWithLifecycle()
    CountRow("About Bushline", null, Icons.Info, alert = UpdateText.alert(updates?.value), divider = false) { open(Route.About) }
}

/** Only while the user has not allowed Bushline in the Pebble app, which is the one place to do so. */
@Composable
private fun PebbleRow() {
    val context = LocalContext.current
    val app by produceState<Intent?>(null) { value = pebbleApp(context) }
    app?.let { CountRow("Pebble", null, Icons.Watch, Modifier.testTag("shelf-pebble"), alert = "Allow Bushline in the Pebble app") { runCatching { context.startActivity(it) } } }
}

/** Between groups: a gap and a firmer rule than between rows. */
@Composable
private fun Group() {
    Spacer(Modifier.height(8.dp))
    HorizontalDivider(color = Alidade.Line)
    Spacer(Modifier.height(4.dp))
}

/** Never let a size or update notice hide a map that needs repair. */
internal fun offlineAlert(o: nz.bushline.app.offline.OfflineUi): String? {
    if (o.problem != null) return "Check offline storage"
    val damaged = o.areas.count { it.job == null && it.installed?.needsRepair == true }
    val phases = o.areas.mapNotNull { it.job?.phase }
    return when {
        damaged == 1 -> "1 map needs repair"
        damaged > 1 -> "$damaged maps need repair"
        nz.bushline.app.offline.JobPhase.Failed in phases -> "A download stopped"
        nz.bushline.app.offline.JobPhase.WaitingForUnmetered in phases -> "Waiting for an unmetered network"
        nz.bushline.app.offline.JobPhase.WaitingForNetwork in phases -> "Waiting for signal to download"
        else -> null
    }
}
