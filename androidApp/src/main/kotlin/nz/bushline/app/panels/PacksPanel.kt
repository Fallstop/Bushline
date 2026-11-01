package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import nz.bushline.app.pack.AvailablePack
import nz.bushline.app.pack.CatalogueState
import nz.bushline.app.pack.LibraryState
import nz.bushline.app.pack.MapSource
import nz.bushline.app.pack.PackOrigin
import nz.bushline.app.pack.PackState
import nz.bushline.app.pack.StoreStatus
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

private val COMPONENT_NAMES = mapOf(
    "vector" to "OSM vector basemap",
    "topo" to "Topo50 BP25 raster",
    "doc-tracks" to "DOC tracks",
    "doc-huts" to "DOC huts & shelters",
    "source-provenance" to "Source provenance",
    "attribution" to "Credits & licence texts",
)

/** Offline library: what is on the device, what is downloading, what could be, and the storage it takes. */
@Composable
fun ColumnScope.PacksPanel(state: ShellState, pack: PackState, expanded: Boolean, actions: ShellActions, live: LiveUi) {
    val lib = live.library
    val shown = (pack as? PackState.Ready)?.pack
    val count = (if (lib.bundled is PackState.Ready) 1 else 0) + lib.downloaded.size
    CardHead(eyebrow = "Offline library", title = if (count == 0) "No packs on this device" else "$count pack${if (count == 1) "" else "s"} on this device")
    when {
        shown != null -> Text("Map: ${if (shown.origin == PackOrigin.Bundled) "included pack" else "downloaded pack"} · " +
            "${Units.bytes(shown.bytesOnDisk)} · works without network", style = Type.mono)
        pack is PackState.Failed -> Text(pack.reason, style = Type.mono)
        else -> Text("Verifying packs…", style = Type.body)
    }
    lib.jobs.firstOrNull { it.live }?.let { JobRow(it, actions.live.packs, compact = !expanded) }
    lib.selectionProblem?.let { Note(it) }
    ActionRow {
        shown?.let { p -> ActionButton("Show coverage", Icons.Frame, onClick = { actions.frame(p.manifest.bounds) }, primary = true) }
        ActionButton("Credits", Icons.Info, onClick = { actions.update { it.openCredits() } })
    }
    if (!expanded) return
    OnDevice(state, lib, actions)
    if (lib.jobs.any { !it.live }) {
        Section("Downloads")
        lib.jobs.filterNot { it.live }.forEach { JobRow(it, actions.live.packs) }
    }
    Available(state, lib, actions)
    Storage(lib, shown?.takeIf { it.origin == PackOrigin.Bundled }?.bytesOnDisk ?: (lib.bundled as? PackState.Ready)?.pack?.bytesOnDisk)
    shown?.let { p ->
        val m = p.manifest
        Section("Shown pack")
        Text(m.coverageLabel, style = Type.body)
        Fact("Revision", m.revision)
        m.components.forEach { c ->
            val zoom = if (c.minZoom != null && c.maxZoom != null) " · z${c.minZoom}–${c.maxZoom}" else ""
            val features = c.featureCount?.let { " · $it features" } ?: ""
            Fact(COMPONENT_NAMES[c.id] ?: c.id, "${Units.bytes(c.bytes)}$zoom$features")
        }
        Section("Not in this pack")
        Text(m.missingCoverage.joinToString(" · ").ifEmpty { "Not stated by the publisher" }, style = Type.body)
    }
}

@Composable
private fun ColumnScope.OnDevice(state: ShellState, lib: LibraryState, actions: ShellActions) {
    val packs = actions.live.packs
    Section("On this device")
    (lib.bundled as? PackState.Ready)?.pack?.let { b ->
        PackRow(packTitle(b.manifest), "Included with the app · ${b.manifest.revision} · ${Units.bytes(b.bytesOnDisk)}", "pack-bundled") {
            if (lib.selection == MapSource.Bundled) Flag("On the map") else ActionButton("Show on map", Icons.Map, onClick = { packs.select(MapSource.Bundled) })
        }
    }
    lib.downloaded.forEach { d ->
        val on = lib.selection == MapSource.Downloaded(d.packId)
        val detail = "Downloaded · ${d.revision} · ${Units.bytes(d.logicalBytes)}" +
            if (d.readiness.renderable) "" else " · stored, but this version of Bushline can't display it"
        PackRow(packTitle(d.projection), detail, "pack-downloaded-${d.packId}") {
            if (state.confirm == Confirm.DeletePack(d.packId)) {
                ActionButton("Keep", null, onClick = { actions.update { it.copy(confirm = null) } })
                ActionButton("Delete ${Units.bytes(d.logicalBytes)}", Icons.Trash, primary = true, onClick = { packs.delete(d.packId) })
            } else {
                if (on) Flag("On the map")
                else if (d.readiness.renderable) ActionButton("Show on map", Icons.Map, onClick = { packs.select(MapSource.Downloaded(d.packId)) })
                if (!lib.busy) ActionButton("Delete", Icons.Trash, onClick = { actions.update { it.copy(confirm = Confirm.DeletePack(d.packId)) } })
            }
        }
        if (state.confirm == Confirm.DeletePack(d.packId)) Note(
            if (on) "The map switches to the included pack first. Files are freed once the map has let go of them."
            else "Delete this pack from the device? You can download it again later.",
        )
    }
    if (lib.store is StoreStatus.Unavailable) Note((lib.store as StoreStatus.Unavailable).message)
}

@Composable
private fun ColumnScope.Available(state: ShellState, lib: LibraryState, actions: ShellActions) {
    val packs = actions.live.packs
    Section("Available to download")
    when (val c = lib.catalogue) {
        CatalogueState.NotConfigured -> Text("Downloading more packs isn't available yet. The included pack works fully offline.", style = Type.body)
        CatalogueState.Idle -> {
            Text("Bushline only goes online when you ask it to.", style = Type.small)
            ActionRow { ActionButton("Check for packs", Icons.Download, onClick = packs.checkCatalogue) }
        }
        CatalogueState.Loading -> Text("Checking for packs…", style = Type.body)
        is CatalogueState.Failed -> {
            Text(c.message, style = Type.body)
            ActionRow { ActionButton("Try again", Icons.Download, onClick = packs.checkCatalogue) }
        }
        is CatalogueState.Loaded -> {
            if (c.packs.isEmpty()) Text("No packs are offered right now.", style = Type.body)
            c.packs.forEach { AvailableRow(it, state, lib, actions) }
            if (c.unverified > 0) Note("${c.unverified} listed pack${if (c.unverified == 1) "" else "s"} failed verification and ${if (c.unverified == 1) "is" else "are"} not offered.")
            ActionRow { ActionButton("Check again", Icons.Download, onClick = packs.checkCatalogue) }
        }
    }
}

@Composable
private fun AvailableRow(a: AvailablePack, state: ShellState, lib: LibraryState, actions: ShellActions) {
    val installed = lib.downloaded(a.packId)?.revision == a.revision
    val job = lib.job(a.packId)
    val sameAsBundled = (lib.bundled as? PackState.Ready)?.pack?.manifest?.let { it.packId == a.packId && it.revision == a.revision } == true
    val size = a.manifest.totalUniqueBytes
    val detail = listOfNotNull(
        "${a.revision} · ${Units.bytes(size)}",
        if (sameAsBundled) "same revision as the included pack" else null,
        if (!a.readiness.renderable) "this version of Bushline can't display it" else null,
    ).joinToString(" · ")
    PackRow(packTitle(a.projection), detail, "pack-available-${a.packId}") {
        when {
            installed -> Flag("Downloaded")
            job != null -> Flag(if (job.live) "Downloading" else "In Downloads")
            !a.readiness.renderable -> Flag("Not supported", warn = true)
            state.confirm == Confirm.Download(a.packId, a.revision) -> {
                ActionButton("Not now", null, onClick = { actions.update { it.copy(confirm = null) } })
                ActionButton("Download", Icons.Download, primary = true, onClick = { actions.live.packs.download(a.manifest) })
            }
            lib.busy -> Flag("After the current download")
            else -> ActionButton("Download ${Units.bytes(size)}", Icons.Download, onClick = {
                actions.update { it.copy(confirm = Confirm.Download(a.packId, a.revision)) }
            })
        }
    }
    if (state.confirm == Confirm.Download(a.packId, a.revision)) {
        val free = lib.usage?.let { (it.usableBytes - it.safetyReserveBytes).coerceAtLeast(0) }
        Note("Downloads ${Units.bytes(size)}" + (free?.let { " of the ${Units.bytes(it)} free" } ?: "") +
            ", over mobile data if Wi-Fi is off. Every file is checked before the pack can be used. You can pause and resume.")
    }
}

@Composable
private fun ColumnScope.Storage(lib: LibraryState, bundledBytes: Long?) {
    val u = lib.usage
    Section("Storage")
    bundledBytes?.let { Fact("Included pack copy", Units.bytes(it)) }
    if (u == null) return Fact("Downloaded packs", if (lib.store == StoreStatus.Opening) "Checking…" else "Unavailable")
    Fact("Downloaded packs", Units.bytes(u.uniqueObjectBytes - u.reclaimableObjectBytes))
    if (u.partialBytes > 0) Fact("Partial downloads", Units.bytes(u.partialBytes))
    if (u.retainedOldBytes > 0) Fact("Still in use", "${Units.bytes(u.retainedOldBytes)} held by the map or an update")
    if (u.reclaimableObjectBytes > 0) Fact("Waiting to be freed", Units.bytes(u.reclaimableObjectBytes))
    Fact("Free on device", Units.bytes(u.usableBytes))
    Note("Sizes are file lengths; the space used on flash can differ slightly.")
}
