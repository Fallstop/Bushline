package nz.bushline.app.panels

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import nz.bushline.app.share.GpxArchive
import nz.bushline.app.share.GpxExportModel
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

@Composable
internal fun ColumnScope.ExportPage(live: LiveUi, nav: PageNav, model: GpxExportModel = viewModel()) {
    val status by model.status.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), model::destination)
    var routes by rememberSaveable { mutableStateOf(true) }
    var walks by rememberSaveable { mutableStateOf(true) }
    var places by rememberSaveable { mutableStateOf(true) }
    val rows = live.yours
    val recorded = remember(live.walks) { live.walks.filter { it.fixCount > 0 } }
    val empty = live.walks.size - recorded.size
    PeekArea {
        Header("Export GPX files", "Save a ZIP you can open on another device.", nav)
        status?.let {
            Note(it.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    if (status?.running == true) {
        ActionRow { ActionButton("Cancel export", null, { model.stop() }) }
        return
    }
    live.libraryProblem?.let { Note(it) }
    if (rows.routes.isNotEmpty()) Toggle("Routes · ${rows.routes.size}", routes) { routes = it }
    if (recorded.isNotEmpty()) Toggle("Walks · ${recorded.size}", walks, detail = "Includes recorded times") { walks = it }
    if (empty > 0) Note(if (empty == 1) "1 walk has no positions to export." else "$empty walks have no positions to export.")
    if (rows.places.isNotEmpty()) Toggle("Places · ${rows.places.size}", places, detail = "Includes private notes") { places = it }
    val selection = GpxArchive(
        if (routes) rows.routes else emptyList(),
        if (walks) recorded else emptyList(),
        if (places) rows.places else emptyList(),
    )
    val count = selection.fileCount
    ActionRow {
        ActionButton("Save ZIP", Icons.Download, enabled = count > 0, primary = true, onClick = {
            model.choose(selection) { picker.launch("Bushline GPX.zip") }
        })
    }
    Section(when (count) {
        0 -> "Choose what to include"
        1 -> "1 GPX file"
        else -> "$count GPX files"
    })
    Text("Each route and walk gets its own file. Places are grouped together. The ZIP contains exact locations. Keep it private.", style = Type.body)
    Section("On another device")
    Text("Unzip the files, then choose Import GPX in the Library. Walks open as tracks and isolated fixes as places. Maps, layers and draft routes stay on this device.", style = Type.body)
}
