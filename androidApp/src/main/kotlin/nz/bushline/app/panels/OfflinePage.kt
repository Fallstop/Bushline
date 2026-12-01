package nz.bushline.app.panels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.BushlineApplication
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.download.StorageUsage
import nz.bushline.app.offline.AreaDraft
import nz.bushline.app.offline.AreaUi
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

/**
 * Offline maps: the areas on this phone, framed on the map with their names, and the space they take.
 * A download in progress gets one line at the top; its layers come in below it.
 */
@Composable
fun ColumnScope.OfflinePage(state: ShellState, actions: ShellActions, nav: PageNav) {
    val offline = offlineAreas()
    val ui by offline.state.collectAsStateWithLifecycle()
    val fills by offline.fills.collectAsStateWithLifecycle()
    val graph = (LocalContext.current.applicationContext as BushlineApplication).graph
    val doc by graph.doc.collectAsStateWithLifecycle()
    // The national DOC files are offline map data too, so they are on the storage rule.
    val docBytes by produceState(0L, doc) {
        value = withContext(Dispatchers.IO) { doc?.let { d -> listOfNotNull(d.tracksFile, d.hutsFile, d.campsitesFile).sumOf { it.length() } } ?: 0L }
    }
    if (state.route == Route.Offline) LaunchedEffect(Unit) { offline.draft.value = null }
    LaunchedEffect(ui.opening) {
        if (ui.opening || OfflineFraming.framed) return@LaunchedEffect
        OfflineFraming.framed = true
        bounds(ui.areas.map { it.record.ring })?.let { actions.frame(it) }
    }
    val installed = ui.installed
    val shown = ui.areas.firstOrNull { it.job?.phase == JobPhase.Running } ?: ui.areas.firstOrNull { it.job != null }
    val finished = justFinished(ui.areas)
    PeekArea {
        Header("Offline maps", when {
            ui.opening -> null
            installed.isEmpty() -> "Nothing downloaded yet"
            else -> "${installed.size} area${if (installed.size == 1) "" else "s"} · ${Units.bytes(ui.installedBytes)}"
        }, nav)
        when {
            shown != null -> DownloadLine(shown, offline)
            finished != null -> FinishedLine(finished)
        }
        if (ui.configured) ActionRow {
            ActionButton("Download an area", Icons.Download, primary = true, onClick = {
                offline.draft.value = AreaDraft()
                actions.update { it.open(Route.NewArea) }
            })
        } else Note("This build has no map server, so new areas can't be downloaded.")
    }
    if (shown != null) fills[shown.id]?.takeIf { it.pieces.isNotEmpty() }?.let { f ->
        Section("Arriving")
        LayerLines(f, shown.job?.phase == JobPhase.Running)
    }
    if (ui.areas.isNotEmpty()) {
        Section("Areas")
        val pictures = DebugLooks.areaPictures
        val rings = ui.areas.map { it.record.ring }
        ui.areas.forEach { a -> AreaRow(a, pictures, rings) { actions.update { it.open(Route.Area(a.id)) } } }
    }
    Section("Storage")
    Storage(ui.usage, ui.areas, ui.installedBytes, docBytes, ui.topoDiskBytes, doc)
}

/** The area whose download finished in the last few seconds, for its moment in the sheet. */
@Composable
private fun justFinished(areas: List<AreaUi>): AreaUi? {
    val downloading = remember { HashSet<String>() }
    var done by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(areas) {
        areas.forEach { a ->
            if (a.job != null) downloading += a.id
            else if (downloading.remove(a.id) && a.installed != null) done = a.id
        }
    }
    LaunchedEffect(done) { if (done != null) { delay(5000); done = null } }
    return areas.firstOrNull { it.id == done && it.job == null }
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

/**
 * The storage rule: areas in list order (what only that area keeps), then what areas share, the DOC tracks and
 * huts every phone keeps, and finally whatever unfinished downloads hold so far.
 */
@Composable
private fun Storage(u: StorageUsage?, areas: List<AreaUi>, installedBytes: Long, docBytes: Long, topoDisk: Long, doc: DocSnapshot?) {
    if (u == null) return Text("Checking…", style = Type.meta)
    val own = areas.mapNotNull { it.installed?.ownBytes }
    // What unfinished downloads have made durable so far; everything else stored belongs to areas (map metadata too).
    val unfinished = areas.sumOf { it.job?.doneBytes ?: 0 }
    val kept = (u.uniqueObjectBytes + u.partialBytes + u.metadataBytes + topoDisk - unfinished).coerceAtLeast(installedBytes)
    val shared = (kept - own.sum()).coerceAtLeast(0)
    val pending = Alidade.Fix.copy(alpha = 0.55f)
    val parts = own.map { Stored(it, Alidade.Ink) } + Stored(shared, Alidade.Ink) + Stored(docBytes, Alidade.Ink3) + Stored(unfinished, pending)
    val legend = listOfNotNull(
        (Alidade.Ink to "Areas ${Units.bytes(installedBytes)}").takeIf { installedBytes > 0 },
        (Alidade.Ink3 to "DOC tracks and huts ${Units.bytes(docBytes)}").takeIf { docBytes > 0 },
        (pending to "Unfinished ${Units.bytes(unfinished)}").takeIf { unfinished > 0 },
    )
    StorageRule(parts, u.usableBytes, legend)
    if (doc == null) docMissing(null)?.let { Note(it) }
}
