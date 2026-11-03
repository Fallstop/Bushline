package nz.bushline.app.panels

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.plan.UserLayer

/** The maps you brought: show or hide each, set how strongly it draws, rename or remove it. */
@Composable
fun ColumnScope.YourLayersPage(actions: ShellActions, live: LiveUi, nav: PageNav) {
    val y = actions.live.yours
    val undo = rememberUndo()
    var renaming by remember { mutableStateOf<String?>(null) }
    // Removing an image layer deletes its picture, so until the undo passes it is only hidden.
    var held by remember { mutableStateOf(setOf<String>()) }
    val layers = live.yours.layers.filterNot { it.id in held }
    PeekArea {
        Header("Your layers", when {
            layers.isEmpty() -> "Bring your own map"
            else -> "${layers.size} layer${if (layers.size == 1) "" else "s"} · ${layers.count { it.visible }} shown"
        }, nav)
        ActionRow { ActionButton("Add a layer", Icons.Plus, primary = true, onClick = { actions.update { it.open(Route.AddLayer) } }) }
        UndoBar(undo)
    }
    if (layers.isEmpty()) {
        Text("A tile service you use, or a photo or scan of a map that you line up on the map and pin. Your layers draw over the basemap and under DOC tracks.",
            style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
        return
    }
    layers.forEach { l ->
        if (l.id == renaming) RenameField(l.name) { name -> name?.let { y.putLayer(l.copy(name = it)) }; renaming = null }
        else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark(if (l.kind == UserLayer.Kind.IMAGE) Icons.Image else Icons.Layers, Alidade.Tint, Alidade.Ink)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(l.name, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (l.kind == UserLayer.Kind.IMAGE) "Picture pinned on this phone" else "Live tiles · needs signal", style = Type.small, maxLines = 1)
            }
            MoreMenu(l.name, listOf(
                MenuChoice("Rename", Icons.Edit) { renaming = l.id },
                MenuChoice("Delete", Icons.Trash) {
                    held = held + l.id
                    if (l.visible) y.putLayer(l.copy(visible = false))
                    undo.offer(Pending("Deleted “${l.name}”", { y.putLayer(l); held = held - l.id }, { y.removeLayer(l.id) }))
                },
            ))
            Switch(l.visible, onCheckedChange = { y.putLayer(l.copy(visible = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink),
                modifier = Modifier.scale(0.82f).semantics { contentDescription = "Show ${l.name}" })
        }
        if (l.visible && l.id != renaming) ThinSlider(l.opacity, { y.putLayer(l.copy(opacity = it)) }, 0.15f..1f, "${l.name} opacity",
            Modifier.fillMaxWidth().padding(start = 44.dp))
        HorizontalDivider(color = Alidade.Line2)
    }
    Note("Tile layers are fetched live from their service and aren't saved for offline use. Pictures stay on this phone.")
}
