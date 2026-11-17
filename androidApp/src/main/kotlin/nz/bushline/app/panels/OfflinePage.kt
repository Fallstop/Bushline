package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.BushlineApplication
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.download.StorageUsage
import nz.bushline.app.offline.AreaDraft
import nz.bushline.app.offline.JobPhase
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

/** Offline maps: the areas on this phone, their downloads, what is always kept, and the space it all takes. */
@Composable
fun ColumnScope.OfflinePage(state: ShellState, actions: ShellActions, nav: PageNav) {
    val offline = offlineAreas()
    val ui by offline.state.collectAsStateWithLifecycle()
    val graph = (LocalContext.current.applicationContext as BushlineApplication).graph
    val doc by graph.doc.collectAsStateWithLifecycle()
    // The national DOC files are counted with the areas: they are offline map data too.
    val docBytes by produceState(0L, doc) {
        value = withContext(Dispatchers.IO) { doc?.let { d -> listOfNotNull(d.tracksFile, d.hutsFile, d.campsitesFile).sumOf { it.length() } } ?: 0L }
    }
    if (state.route == Route.Offline) LaunchedEffect(Unit) { offline.draft.value = null }
    val installed = ui.installed
    val active = ui.areas.firstOrNull { it.job?.phase == JobPhase.Running }
    PeekArea {
        Header("Offline maps", when {
            installed.isEmpty() -> "Maps for places without signal"
            else -> "${installed.size} area${if (installed.size == 1) "" else "s"} · ${Units.bytes(ui.installedBytes)} · they work without signal"
        }, nav)
        active?.let { JobLine(it, offline, compact = true) }
        if (ui.configured) ActionRow {
            ActionButton("Download an area", Icons.Download, primary = true, onClick = {
                offline.draft.value = AreaDraft()
                actions.update { it.open(Route.NewArea) }
            })
        } else Note("This build has no map server, so new areas can't be downloaded. Areas already on this phone keep working.")
    }
    Section("Areas on this phone")
    when {
        ui.opening -> Text("Checking…", style = Type.meta)
        ui.areas.isEmpty() -> Text("None yet. Download the part of the map you'll be walking in, and it works with no signal at all.", style = Type.body)
    }
    ui.areas.forEach { a -> AreaRow(a, offline, controls = a !== active) { actions.update { it.open(Route.Area(a.id)) } } }
    Section("Always on this phone")
    DocRow(doc, docBytes)
    Section("Storage")
    Storage(ui.usage, docBytes + ui.topoDiskBytes)
}

/** Why DOC data is missing, or null while it loads or once it is here; shared by search and Layers. */
@Composable
fun docMissing(doc: DocSnapshot?): String? {
    val graph = (LocalContext.current.applicationContext as BushlineApplication).graph
    val checked by graph.docChecked.collectAsStateWithLifecycle()
    val stored by graph.doc.collectAsStateWithLifecycle()
    val loaded by graph.tiles.loaded.collectAsStateWithLifecycle()
    val release by graph.tiles.release.collectAsStateWithLifecycle()
    // The page's doc and the graph's arrive by different routes; either one present means it is here.
    return when {
        doc != null || stored != null || !checked || !loaded -> null
        graph.tiles.origin == null -> "This build has no map server, so DOC tracks and huts can't be downloaded."
        release == null -> "DOC tracks and huts aren't on this phone yet; they arrive with the map."
        release?.datasets?.none { it.dataset.id == "doc" } == true -> "This version of the map has no DOC tracks and huts."
        else -> "DOC tracks and huts haven't downloaded yet; they're retried whenever the map refreshes."
    }
}

@Composable
private fun DocRow(doc: DocSnapshot?, bytes: Long) = KeptRow(Icons.Hut, "DOC tracks, huts and campsites", when {
    doc == null -> "Not on this phone yet"
    else -> listOfNotNull("All of New Zealand", bytes.takeIf { it > 0 }?.let { Units.bytes(it) },
        docDate(doc)?.let { "DOC data of $it" }).joinToString(" · ")
})

@Composable
private fun KeptRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).background(Alidade.Tint, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Alidade.Ink, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = Type.label)
            Text(detail, style = Type.small)
        }
    }
}

@Composable
/** [otherBytes]: DOC data and kept Topo blocks, which live outside the area store. */
private fun ColumnScope.Storage(u: StorageUsage?, otherBytes: Long) {
    if (u == null) return Text("Checking…", style = Type.meta)
    val used = u.uniqueObjectBytes + u.partialBytes + u.metadataBytes + otherBytes
    Text("Bushline uses ${Units.bytes(used)} · ${Units.bytes(u.usableBytes)} free on this phone", style = Type.label, modifier = Modifier.padding(bottom = 6.dp))
    Bar(used.toDouble() / (used + u.usableBytes).coerceAtLeast(1), Alidade.Ink)
    val extra = listOfNotNull(
        u.partialBytes.takeIf { it > 0 }?.let { "${Units.bytes(it)} in unfinished downloads" },
        u.reclaimableObjectBytes.takeIf { it > 0 }?.let { "${Units.bytes(it)} being cleared" },
    )
    if (extra.isNotEmpty()) Note(extra.joinToString(" · "))
}
