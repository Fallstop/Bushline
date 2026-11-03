package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.pack.AvailablePack
import nz.bushline.app.pack.CatalogueState
import nz.bushline.app.pack.LibraryState
import nz.bushline.app.pack.MapSource
import nz.bushline.app.pack.PackState
import nz.bushline.app.pack.StoreStatus
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

/** Offline maps: what is on the device, what is downloading, what could be, and the space it takes. */
@Composable
fun ColumnScope.PacksPanel(state: ShellState, pack: PackState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val lib = live.library
    val shown = (pack as? PackState.Ready)?.pack
    val count = (if (lib.bundled is PackState.Ready) 1 else 0) + lib.downloaded.size
    PeekArea {
        Header("Offline maps", when {
            pack is PackState.Failed -> pack.reason
            count == 0 -> "None on this device"
            else -> "$count on this device · work without signal"
        }, nav)
        lib.jobs.firstOrNull { it.live }?.let { JobRow(it, actions.live.packs, compact = true) }
        lib.selectionProblem?.let { Note(it) }
    }
    OnDevice(state, lib, actions)
    if (lib.jobs.any { !it.live }) {
        Section("Downloads")
        lib.jobs.filterNot { it.live }.forEach { JobRow(it, actions.live.packs) }
    }
    Available(state, lib, actions)
    Storage(lib, (lib.bundled as? PackState.Ready)?.pack?.bytesOnDisk)
    shown?.manifest?.let { m ->
        Section("Not in the shown map")
        Text(m.missingCoverage.joinToString(" · ").ifEmpty { "Not stated by the publisher" }, style = Type.meta)
    }
}

@Composable
private fun ColumnScope.OnDevice(state: ShellState, lib: LibraryState, actions: ShellActions) {
    val packs = actions.live.packs
    Section("On this device")
    (lib.bundled as? PackState.Ready)?.pack?.let { b ->
        PackRow(packTitle(b.manifest), "Included with the app · ${Units.bytes(b.bytesOnDisk)}", "pack-bundled", trailing = {
            if (lib.selection == MapSource.Bundled) Flag("On map") else ActionButton("Show", null, onClick = { packs.select(MapSource.Bundled) })
        })
    }
    lib.downloaded.forEach { d ->
        val on = lib.selection == MapSource.Downloaded(d.packId)
        val confirming = state.confirm == Confirm.DeletePack(d.packId)
        val detail = "Downloaded · ${Units.bytes(d.logicalBytes)}" + if (d.readiness.renderable) "" else " · this version can't show it"
        PackRow(packTitle(d.projection), detail, "pack-downloaded-${d.packId}",
            trailing = {
                if (on) Flag("On map") else if (d.readiness.renderable) ActionButton("Show", null, onClick = { packs.select(MapSource.Downloaded(d.packId)) })
                if (!lib.busy && !confirming) RoundIcon(Icons.Trash, "Delete ${packTitle(d.projection)}", { actions.update { it.copy(confirm = Confirm.DeletePack(d.packId)) } })
            },
            below = if (!confirming) null else ({
                Note(if (on) "The map switches to the included one first." else "You can download it again later.")
                ActionRow(Modifier.padding(bottom = 10.dp)) {
                    ActionButton("Keep", null, onClick = { actions.update { it.copy(confirm = null) } })
                    ActionButton("Delete ${Units.bytes(d.logicalBytes)}", Icons.Trash, primary = true, onClick = { packs.delete(d.packId) })
                }
            }),
        )
    }
    if (lib.store is StoreStatus.Unavailable) Note((lib.store as StoreStatus.Unavailable).message)
}

@Composable
private fun ColumnScope.Available(state: ShellState, lib: LibraryState, actions: ShellActions) {
    val packs = actions.live.packs
    Section("Get more")
    when (val c = lib.catalogue) {
        CatalogueState.NotConfigured -> Text("Downloads aren't available in this build yet.", style = Type.meta)
        CatalogueState.Idle -> ActionRow { ActionButton("Check for maps", Icons.Download, onClick = packs.checkCatalogue) }
        CatalogueState.Loading -> Text("Checking…", style = Type.meta)
        is CatalogueState.Failed -> {
            Text(c.message, style = Type.meta)
            ActionRow { ActionButton("Try again", Icons.Download, onClick = packs.checkCatalogue) }
        }
        is CatalogueState.Loaded -> {
            if (c.packs.isEmpty()) Text("No maps are offered right now.", style = Type.meta)
            c.packs.forEach { AvailableRow(it, state, lib, actions) }
            if (c.unverified > 0) Note("${c.unverified} listed map${if (c.unverified == 1) "" else "s"} failed verification and ${if (c.unverified == 1) "isn't" else "aren't"} offered.")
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
    val confirming = state.confirm == Confirm.Download(a.packId, a.revision)
    val detail = listOfNotNull(Units.bytes(size), if (sameAsBundled) "same as the included map" else null,
        if (!a.readiness.renderable) "this version can't show it" else null).joinToString(" · ")
    PackRow(packTitle(a.projection), detail, "pack-available-${a.packId}",
        trailing = {
            when {
                installed -> Flag("Downloaded")
                job != null -> Flag(if (job.live) "Downloading" else "In Downloads")
                !a.readiness.renderable -> Flag("Not supported", warn = true)
                confirming -> Unit
                lib.busy -> Flag("Queued after current")
                else -> RoundIcon(Icons.Download, "Download ${packTitle(a.projection)}, ${Units.bytes(size)}", {
                    actions.update { it.copy(confirm = Confirm.Download(a.packId, a.revision)) }
                })
            }
        },
        below = if (!confirming) null else ({
            val free = lib.usage?.let { (it.usableBytes - it.safetyReserveBytes).coerceAtLeast(0) }
            Note("${Units.bytes(size)}" + (free?.let { " of ${Units.bytes(it)} free" } ?: "") + ". Uses mobile data if Wi-Fi is off; pause any time.")
            ActionRow(Modifier.padding(bottom = 10.dp)) {
                ActionButton("Not now", null, onClick = { actions.update { it.copy(confirm = null) } })
                ActionButton("Download", Icons.Download, primary = true, onClick = { actions.live.packs.download(a.manifest) })
            }
        }),
    )
}

@Composable
private fun ColumnScope.Storage(lib: LibraryState, bundledBytes: Long?) {
    val u = lib.usage
    Section("Storage")
    if (u == null) return Text(if (lib.store == StoreStatus.Opening) "Checking…" else "Unavailable", style = Type.meta)
    val used = (bundledBytes ?: 0) + u.uniqueObjectBytes + u.partialBytes
    Text("${Units.bytes(used)} used · ${Units.bytes(u.usableBytes)} free", style = Type.label, modifier = Modifier.padding(bottom = 6.dp))
    Bar(used.toDouble() / (used + u.usableBytes).coerceAtLeast(1), Alidade.Ink)
    val extra = listOfNotNull(
        u.partialBytes.takeIf { it > 0 }?.let { "${Units.bytes(it)} partial" },
        u.retainedOldBytes.takeIf { it > 0 }?.let { "${Units.bytes(it)} still in use" },
        u.reclaimableObjectBytes.takeIf { it > 0 }?.let { "${Units.bytes(it)} waiting to be freed" },
    )
    if (extra.isNotEmpty()) Note(extra.joinToString(" · "))
}

/** One line for the Library's Offline maps row. */
fun offlineSummary(lib: LibraryState): String {
    val count = (if (lib.bundled is PackState.Ready) 1 else 0) + lib.downloaded.size
    val bytes = ((lib.bundled as? PackState.Ready)?.pack?.bytesOnDisk ?: 0) + lib.downloaded.sumOf { it.logicalBytes }
    return when {
        lib.busy -> "Downloading…"
        count == 0 -> "None on this device"
        else -> "$count on this device · ${Units.bytes(bytes)}"
    }
}
