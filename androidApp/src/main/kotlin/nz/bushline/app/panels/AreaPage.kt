package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.offline.JobPhase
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
import nz.bushline.shared.offline.AreaGeometry

/**
 * One offline area. Opening it frames the area on the map, so the map leads; the page says what it holds
 * and how big it is. Rename, update and delete are there, quietly, at the end.
 */
@Composable
fun ColumnScope.AreaPage(id: String, state: ShellState, actions: ShellActions, nav: PageNav) {
    val offline = offlineAreas()
    val ui by offline.state.collectAsStateWithLifecycle()
    val fills by offline.fills.collectAsStateWithLifecycle()
    val a = ui.area(id) ?: return run {
        PeekArea { Header("Area", "Removed from this phone", nav) }
    }
    val show = { bounds(listOf(a.record.ring))?.let(actions.frame) }
    LaunchedEffect(id) { show() }
    val installed = a.installed
    val deleting = state.confirm == Confirm.Delete(Route.Area(id))
    var renaming by rememberSaveable(id) { mutableStateOf(false) }
    val size = AreaGeometry.size(a.record.ring)
    PeekArea {
        Header(a.name, layerList(a.record.layers), nav, kicker = "Offline area")
        if (installed != null && a.job == null) Readings(listOf(
            reading(Units.bytes(installed.bytes), "on phone"),
            reading("${Units.number(size.areaKm2.coerceAtLeast(1.0))} km²", "ground"),
        ), ReadingsKind.Place)
        if (a.job != null) DownloadLine(a, offline, showName = false)
        a.update?.takeIf { a.job == null }?.let { u ->
            Text(updateText(u), style = Type.body, modifier = Modifier.padding(top = 10.dp))
            ActionRow { ActionButton(if (u.downloadBytes > 0) "Update · ${Units.bytes(u.downloadBytes)}" else "Update", Icons.Download, primary = true, onClick = { offline.update(id) }) }
        }
    }
    fills[id]?.takeIf { a.job != null && it.pieces.isNotEmpty() }?.let { f ->
        Section("Arriving")
        LayerLines(f, a.job?.phase == JobPhase.Running)
    }
    installed?.quote?.let { q ->
        Section("In this area")
        LAYER_ORDER.mapNotNull { q.layer(it) }.filter { it.id in a.record.layers }.forEach { Fact(layerLabel(it.id), layerFacts(it)) }
        Fact("Map version", dayText(installed.published.take(10)) ?: installed.release, divider = false)
    }
    if (renaming) {
        Section("Name")
        NameField(a.name) { offline.rename(id, it); renaming = false }
    }
    ActionRow(Modifier.padding(top = 14.dp)) {
        if (!renaming) ActionButton("Rename", Icons.Edit, onClick = { renaming = true })
        ActionButton("Delete", Icons.Trash, onClick = { actions.update { it.copy(confirm = Confirm.Delete(Route.Area(id))) } })
        RoundIcon(Icons.Frame, "Show ${a.name} on the map", { show() })
    }
    if (deleting) {
        val frees = installed?.ownBytes ?: 0
        Note(when {
            installed == null -> "Removes it and what has downloaded so far."
            frees > 0 -> "Frees ${Units.bytes(frees)}. Parts shared with other areas stay."
            else -> "Its parts are shared with other areas, so this frees little space."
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

/** Topo packs share no tiles from one edition to the next, so a Topo update is the whole Topo of the area. */
fun updateText(u: UpdateUi): String {
    if (u.downloadBytes == 0L) return "A newer map rearranges the files here. Nothing new to download."
    val raster = u.downloadBytes - u.topoBytes
    val parts = listOfNotNull(
        if (u.changed > 0) "A newer map changes ${u.changed} file${if (u.changed == 1) "" else "s"} here: ${Units.bytes(raster)}." else null,
        when {
            !u.topo -> null
            u.topoFirst -> "Topo is now drawn on the phone, so this area needs it again: ${Units.bytes(u.topoBytes)}."
            else -> "Topo has a new edition, so this area's Topo downloads again in full: ${Units.bytes(u.topoBytes)}."
        },
    )
    return parts.joinToString(" ") + " The area keeps working while it updates."
}

/** "26 Nov 2026" from an ISO date. */
fun dayText(iso: String): String? =
    runCatching { java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH).format(java.time.LocalDate.parse(iso)) }.getOrNull()
