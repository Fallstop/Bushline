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
import androidx.compose.runtime.key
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
    val undo = rememberUndo()
    var renaming by remember { mutableStateOf<String?>(null) }
    val all = live.yours.layers.filterNot { it.id in undo.gone }
    val layers = all.filterNot { it.id == undo.pending?.id }
    PeekArea {
        Header("Your layers", when {
            layers.isEmpty() -> "Bring your own map"
            else -> "${layers.size} layer${if (layers.size == 1) "" else "s"} · ${layers.count { it.visible }} shown"
        }, nav)
        ActionRow { ActionButton("Add a layer", Icons.Plus, primary = true, onClick = { actions.update { it.open(Route.AddLayer) } }) }
    }
    if (all.isEmpty()) {
        Text("An online map you use, or a photo or scan of a map that you line up and pin. Your layers draw over the basemap and under DOC tracks.",
            style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
        return
    }
    all.forEach { l -> key(l.id) { if (l.id == undo.pending?.id) UndoBar(undo) else LayerRow(l, l.id == renaming, undo, actions) { renaming = it } } }
    Note("Online maps need signal and aren't saved for offline use. Pictures stay on this phone.")
}

@Composable
private fun LayerRow(l: UserLayer, renaming: Boolean, undo: UndoState, actions: ShellActions, rename: (String?) -> Unit) {
    val y = actions.live.yours
    if (renaming) RenameField(l.name) { name -> name?.let { y.putLayer(l.copy(name = it)) }; rename(null) }
    else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(if (l.kind == UserLayer.Kind.IMAGE) Icons.Image else Icons.Layers, Alidade.Ink)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(l.name, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (l.kind == UserLayer.Kind.IMAGE) "Picture on this phone" else "Online map · needs signal", style = Type.small, maxLines = 1)
        }
        MoreMenu(l.name, listOfNotNull(
            if (l.kind == UserLayer.Kind.IMAGE && l.corners.size == 4) MenuChoice("Adjust corners", Icons.Frame) {
                val edit = Route.Align.Edit(nz.bushline.app.shell.ImageAdjustment(l))
                actions.update { it.open(edit) }
            } else null,
            MenuChoice("Rename", Icons.Edit) { rename(l.id) },
            // Switched off at once so the map shows the deletion; the picture file goes only once the undo passes.
            MenuChoice("Delete", Icons.Trash) {
                undo.offer(Pending(l.id, "Deleted “${l.name}”", { y.removeLayer(l.id) }, { y.putLayer(l) }))
                if (l.visible) y.putLayer(l.copy(visible = false))
            },
        ))
        Switch(l.visible, onCheckedChange = { y.putLayer(l.copy(visible = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink),
            modifier = Modifier.scale(0.82f).semantics { contentDescription = "Show ${l.name}" })
    }
    if (l.visible && !renaming) ThinSlider(l.opacity, { y.putLayer(l.copy(opacity = it)) }, 0.15f..1f, "${l.name} opacity",
        Modifier.fillMaxWidth().padding(start = 44.dp))
    HorizontalDivider(color = Alidade.Line2)
}
