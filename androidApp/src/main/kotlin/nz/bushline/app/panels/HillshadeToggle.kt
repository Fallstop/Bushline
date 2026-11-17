package nz.bushline.app.panels

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapCredits
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.elevation.DemEncoding

/** Relief shading from the release's elevation layer, for OSM; it says where it is drawn and where it is not. */
@Composable
fun HillshadeToggle(state: ShellState, live: LiveUi, actions: ShellActions) {
    val index = MapCredits.index(live.release, "elevation")?.takeIf { DemEncoding.of(it.layer)?.drawableByMapLibre == true }
    val on = state.overlays.hillshade && index != null
    val detail = when {
        index == null -> "This version of the map has no heights to shade"
        state.basemap == Basemap.Aerial -> "Not drawn over aerial photos, which have their own light and shade"
        state.basemap == Basemap.Topo -> "For OSM. Topo has its own shading, as the printed maps do"
        else -> "Shading that shows the shape of the land"
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("hillshade-toggle")
            .toggleable(on, enabled = index != null, role = Role.Switch) { v -> actions.update { it.copy(overlays = it.overlays.copy(hillshade = v)) } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text("Hill shading", style = Type.label.copy(color = if (index != null) Alidade.Ink else Alidade.Ink3))
            Text(detail, style = Type.small)
        }
        Switch(checked = on, onCheckedChange = null, enabled = index != null,
            colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink), modifier = Modifier.scale(0.82f))
    }
}
