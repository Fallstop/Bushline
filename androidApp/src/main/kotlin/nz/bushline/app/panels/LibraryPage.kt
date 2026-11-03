package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.BuildConfig
import nz.bushline.app.pack.PackState
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

/** Everything that is not the map. New areas of the app are added here, not as tabs. */
@Composable
fun ColumnScope.LibraryPage(pack: PackState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val lib = live.library
    val count = (if (lib.bundled is PackState.Ready) 1 else 0) + lib.downloaded.size
    val bytes = ((lib.bundled as? PackState.Ready)?.pack?.bytesOnDisk ?: 0) + lib.downloaded.sumOf { it.logicalBytes }
    PeekArea { Header("Library", null, nav) }
    val open = { r: Route -> actions.update { it.open(r) } }
    NavRow(Icons.Pack, "Offline maps", when {
        lib.busy -> "Downloading…"
        count == 0 -> "None on this device"
        else -> "$count on this device · ${Units.bytes(bytes)}"
    }) { open(Route.Offline) }
    Divider()
    NavRow(Icons.Sky, "Position & satellites", LiveText.position(live).description) { open(Route.Position) }
    Divider()
    NavRow(Icons.Info, "Sources & licences", null) { open(Route.Credits) }
    Divider()
    NavRow(Icons.Notices, "Open-source notices", null) { open(Route.Notices) }
    Text("Bushline ${BuildConfig.VERSION_NAME}", style = Type.small, modifier = Modifier.padding(top = 18.dp))
}

@Composable
private fun Divider() = HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = 44.dp))
