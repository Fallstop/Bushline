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
import nz.bushline.app.offline.TOPO_LAYER
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.topo.WalkCoverage
import nz.bushline.app.topo.WalkNetwork
import nz.bushline.shared.format.Units
import nz.bushline.app.offline.ReferenceSize

/** Match the map being browsed. Aerial imagery and elevation can dwarf a whole Topo trip. */
internal fun downloadDraft(base: Basemap) = AreaDraft(layers = when (base) {
    Basemap.Topo -> setOf("osm", TOPO_LAYER)
    Basemap.Vector -> setOf("osm")
    Basemap.Aerial -> setOf("osm", "aerial", "satellite")
})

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
    val guide by graph.guide.collectAsStateWithLifecycle()
    val catalog by graph.places.catalog.collectAsStateWithLifecycle()
    val network by graph.network.coverage.collectAsStateWithLifecycle()
    val reference by produceState(ReferenceSize(), doc, guide, catalog, network.ready, network.stored, network.downloading) {
        value = withContext(Dispatchers.IO) { graph.referenceSize() }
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
            installed.isEmpty() -> "No areas saved yet"
            else -> "${installed.size} area${if (installed.size == 1) "" else "s"} · ${Units.bytes(ui.installedBytes)}"
        }, nav)
        when {
            shown != null -> DownloadLine(shown, offline)
            finished != null -> FinishedLine(finished)
        }
        if (ui.problem != null) {
            Note(ui.problem!!)
            ActionRow { ActionButton("Try again", null, onClick = offline::retryOpening) }
        } else if (ui.configured) ActionRow {
            ActionButton("Download an area", Icons.Download, primary = true, onClick = {
                offline.draft.value = downloadDraft(state.basemap)
                actions.update { it.open(Route.NewArea) }
            })
        } else Note("This build has no map server, so new areas can't be downloaded.")
    }
    if (ui.configured) OfflineNetworks()
    if (shown != null) fills[shown.id]?.let { LayerLines(it, shown.job) }
    if (ui.areas.isNotEmpty()) {
        Section("Areas")
        val pictures = DebugLooks.areaPictures
        val rings = ui.areas.map { it.record.ring }
        ui.areas.forEach { a -> AreaRow(a, pictures, rings) { actions.update { it.open(Route.Area(a.id)) } } }
    }
    if (ui.configured) {
        Section("Across New Zealand")
        NetworkRow(graph.network, network)
        if (doc != null) Fact("DOC", "Tracks, huts and campsites offline")
        if (catalog != null) Fact("Place names", "Search offline", divider = false)
    }
    Section("Storage")
    Storage(ui.usage, ui.areas, ui.installedBytes, reference, ui.topoDiskBytes, doc)
}

@Composable
internal fun OfflineNetworks() {
    val offline = offlineAreas()
    val only by offline.unmeteredOnly.collectAsStateWithLifecycle()
    Toggle("Unmetered downloads only", only, last = true,
        detail = if (only) "Offline maps and routing wait for unmetered Wi-Fi or Ethernet."
        else "Offline maps and routing can use mobile data.",
        onChange = offline::setUnmeteredOnly)
}

@Composable
private fun NetworkRow(network: WalkNetwork, status: WalkCoverage) {
    val size = status.total.takeIf { it > 0 }?.let(Units::bytes)
    when {
        status.downloading -> Fact(if (status.ready) "Updating routes" else "Downloading", "${Units.bytes(status.received!!)} of $size · roads and tracks")
        status.waiting -> Fact("Routing", if (status.ready) "Offline · Update waiting for unmetered data" else "Waiting for an unmetered network")
        status.ready -> Fact("Routing", "Roads and tracks offline")
        status.checking -> Fact("Routing", "Checking this phone…")
        status.failed || !status.available -> NavRow(Icons.Download, "Retry offline routing", "Connect to get NZ roads and tracks") { network.keepAll() }
        size != null -> ListRow("Download offline routing", "All NZ roads and tracks", size, network::keepAll, leading = { Mark(Icons.Route, Alidade.Ink) })
        else -> Fact("Routing", "Connect to plan on roads and tracks")
    }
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
private fun Storage(u: StorageUsage?, areas: List<AreaUi>, installedBytes: Long, reference: ReferenceSize, topoDisk: Long, doc: DocSnapshot?) {
    if (u == null) return Text("Checking…", style = Type.meta)
    val own = areas.mapNotNull { it.installed?.ownBytes }
    // What unfinished downloads have made durable so far; everything else stored belongs to areas (map metadata too).
    val unfinished = areas.sumOf { it.job?.doneBytes ?: 0 }
    val kept = (u.uniqueObjectBytes + u.partialBytes + u.metadataBytes + topoDisk - unfinished).coerceAtLeast(installedBytes)
    val shared = (kept - own.sum()).coerceAtLeast(0)
    val pending = Alidade.Fix.copy(alpha = 0.55f)
    val parts = own.map { Stored(it, Alidade.Ink) } + Stored(shared, Alidade.Ink) +
        Stored(reference.maps, Alidade.Ink3) + Stored(reference.routing, Alidade.MarkerInk) + Stored(unfinished, pending)
    val legend = listOfNotNull(
        (Alidade.Ink to "Areas ${Units.bytes(kept)}").takeIf { kept > 0 },
        (Alidade.Ink3 to "Map data ${Units.bytes(reference.maps)}").takeIf { reference.maps > 0 },
        (Alidade.MarkerInk to "Routing ${Units.bytes(reference.routing)}").takeIf { reference.routing > 0 },
        (pending to "Unfinished ${Units.bytes(unfinished)}").takeIf { unfinished > 0 },
    )
    StorageRule(parts, u.usableBytes, legend)
    if (doc == null) docMissing(null)?.let { Note(it) }
}
