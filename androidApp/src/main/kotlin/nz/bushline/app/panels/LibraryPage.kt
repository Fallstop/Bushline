package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.YourKind
import nz.bushline.app.theme.Alidade

/**
 * The Library: everything you own, each kind opening to a list you can manage, then the maps you
 * keep, then the app itself. Each row is a name and how many; a line under it only when something
 * needs doing.
 */
@Composable
fun ColumnScope.LibraryPage(actions: ShellActions, live: LiveUi, nav: PageNav) {
    val offline by offlineAreas().state.collectAsStateWithLifecycle()
    val y = live.yours
    val open = { r: Route -> actions.update { it.open(r) } }
    val list = { k: YourKind -> actions.update { it.showYours(k) } }
    PeekArea { Header("Library", null, nav) }
    Spacer(Modifier.height(10.dp))
    CountRow("Routes", y.routes.size, Modifier.testTag("shelf-routes")) { list(YourKind.Routes) }
    CountRow("Places", y.places.size, Modifier.testTag("shelf-places")) { list(YourKind.Places) }
    CountRow("Walks", live.walks.size, Modifier.testTag("shelf-walks"), divider = false) { list(YourKind.Walks) }
    Group()
    CountRow("Your layers", y.layers.size, Modifier.testTag("shelf-layers")) { open(Route.YourLayers) }
    CountRow("Offline maps", offline.installed.size, Modifier.testTag("shelf-offline"),
        alert = offlineAlert(offline), divider = false) { open(Route.Offline) }
    Group()
    CountRow("Your position", null) { open(Route.Position) }
    CountRow("About Bushline", null, divider = false) { open(Route.About) }
}

/** Between groups: a gap and a firmer rule than between rows. */
@Composable
private fun Group() {
    Spacer(Modifier.height(8.dp))
    HorizontalDivider(color = Alidade.Line)
    Spacer(Modifier.height(4.dp))
}

/** Only what needs a hand: a download that stopped, or one waiting for signal. */
private fun offlineAlert(o: nz.bushline.app.offline.OfflineUi): String? {
    val phases = o.areas.mapNotNull { it.job?.phase }
    return when {
        nz.bushline.app.offline.JobPhase.Failed in phases -> "A download stopped"
        nz.bushline.app.offline.JobPhase.WaitingForNetwork in phases -> "Waiting for signal to download"
        else -> null
    }
}
