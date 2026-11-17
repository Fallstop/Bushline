package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.offline.UpdateUi
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.offline.AreaGeometry

/** One offline area: what it holds, which release it is from, and keeping it current or removing it. */
@Composable
fun ColumnScope.AreaPage(id: String, state: ShellState, actions: ShellActions, nav: PageNav) {
    val offline = offlineAreas()
    val ui by offline.state.collectAsStateWithLifecycle()
    val a = ui.area(id) ?: return run {
        PeekArea { Header("Area", "Removed from this phone", nav) }
    }
    val installed = a.installed
    val deleting = state.confirm == Confirm.Delete(Route.Area(id))
    PeekArea {
        Header(a.name, installed?.let { "${Units.bytes(it.bytes)} · ${layerList(a.record.layers)}" } ?: "Not downloaded yet", nav, kicker = "Offline area")
        if (a.job != null) JobLine(a, offline)
        ActionRow {
            ActionButton("Show on map", Icons.Frame, onClick = {
                val r = a.record.ring
                actions.frame(BoundingBox(r.minOf { it.lon }, r.minOf { it.lat }, r.maxOf { it.lon }, r.maxOf { it.lat }))
                actions.update { it.copy(detent = nz.bushline.app.shell.Detent.Peek) }
            })
            RoundIcon(Icons.Trash, "Delete ${a.name}", { actions.update { it.copy(confirm = Confirm.Delete(Route.Area(id))) } })
        }
        if (deleting) {
            val frees = installed?.ownBytes ?: 0
            Note(when {
                installed == null -> "Removes it and whatever of it has downloaded so far."
                frees > 0 -> "Frees ${Units.bytes(frees)}. Map parts shared with other areas stay."
                else -> "Its map parts are shared with other areas, so this frees little space."
            })
            ActionRow(Modifier.padding(bottom = 10.dp)) {
                ActionButton("Keep", null, onClick = { actions.update { it.copy(confirm = null) } })
                ActionButton("Delete area", Icons.Trash, primary = true, onClick = {
                    offline.delete(id)
                    actions.update { it.copy(confirm = null).back() }
                })
            }
        }
    }
    a.update?.let { u ->
        Section("Update")
        Text(updateText(u), style = Type.body)
        ActionRow { ActionButton(if (u.downloadBytes > 0) "Update · ${Units.bytes(u.downloadBytes)}" else "Update", Icons.Download, primary = true, onClick = { offline.update(id) }) }
    }
    Section("Name")
    NameField(a.name) { offline.rename(id, it) }
    Section("Details")
    installed?.quote?.let { q -> LAYER_ORDER.mapNotNull { q.layer(it) }.filter { it.id in a.record.layers }.forEach { Fact(layerLabel(it.id), layerFacts(it)) } }
    installed?.let { i ->
        Fact("Size", Units.bytes(i.bytes) + if (i.ownBytes < i.bytes) " · ${Units.bytes(i.bytes - i.ownBytes)} shared with other areas" else "")
        Fact("Map version", "${i.release} · published ${i.published.take(10)}")
    }
    val size = AreaGeometry.size(a.record.ring)
    Fact("Area", "${AreaGeometry.label(size)} · ${Units.number(size.areaKm2)} km²")
    if (installed == null) Text("This area works offline once it has finished downloading.", style = Type.small.copy(color = Alidade.Ink3), modifier = Modifier.padding(top = 8.dp))
}

/** Topo packs share no tiles from one edition to the next, so a Topo update is the whole Topo of the area. */
fun updateText(u: UpdateUi): String {
    if (u.downloadBytes == 0L) return "A newer map rearranges the files here. Nothing new to download."
    val raster = u.downloadBytes - u.topoBytes
    val parts = listOfNotNull(
        if (u.changed > 0) "A newer map changes ${u.changed} file${if (u.changed == 1) "" else "s"} here: ${Units.bytes(raster)}." else null,
        when {
            !u.topo -> null
            u.topoFirst -> "Topo is now drawn on the phone, so this area needs it downloaded again: ${Units.bytes(u.topoBytes)}."
            else -> "Topo has a new edition. Its changes can't be picked out, so this area's Topo downloads again in full: ${Units.bytes(u.topoBytes)}."
        },
    )
    return parts.joinToString(" ") + " This area keeps working until the update finishes."
}
