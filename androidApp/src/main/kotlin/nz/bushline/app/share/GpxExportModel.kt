package nz.bushline.app.share

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nz.bushline.app.BushlineApplication

internal data class ExportStatus(val message: String, val running: Boolean = false)

/** The activity owns one export, including while the system file picker is on screen. */
internal class GpxExportModel(app: Application) : AndroidViewModel(app) {
    private val _status = MutableStateFlow<ExportStatus?>(null)
    val status = _status.asStateFlow()
    private var pending: GpxArchive? = null
    private var job: Job? = null

    fun choose(selection: GpxArchive, pick: () -> Unit) {
        if (selection.fileCount == 0 || pending != null || job?.isCompleted == false) return
        _status.value = null
        pending = selection
        try {
            pick()
        } catch (_: android.content.ActivityNotFoundException) {
            pending = null
            _status.value = ExportStatus("No file picker available. Try sharing individual GPX files.")
        }
    }

    fun stop() = job?.cancel()

    fun destination(uri: Uri?) {
        val selection = pending
        pending = null
        if (uri == null) return
        if (selection == null || uri.scheme != "content") {
            _status.value = ExportStatus("Reopen Export GPX files and choose a destination again.")
            return
        }
        val app = getApplication<BushlineApplication>()
        val library = app.graph.library
        val files = if (selection.fileCount == 1) "1 GPX file" else "${selection.fileCount} GPX files"
        _status.value = ExportStatus("Preparing $files…", true)
        job = viewModelScope.launch(Dispatchers.IO) {
            val resolver = app.contentResolver
            var writing = false
            try {
                val out = checkNotNull(resolver.openOutputStream(uri, "w"))
                writing = true
                selection.write(out, library::open, { walk -> library.open(walk) { ensureActive() } }) { done ->
                    ensureActive()
                    _status.value = ExportStatus("Saving GPX files · $done of ${selection.fileCount}", true)
                }
                _status.value = ExportStatus("Saved $files in a ZIP.")
            } catch (e: Exception) {
                // CreateDocument grants a new file. Remove only this incomplete export.
                val removed = writing && runCatching {
                    DocumentsContract.isDocumentUri(app, uri) && DocumentsContract.deleteDocument(resolver, uri)
                }.getOrDefault(false)
                val message = if (e is CancellationException) "Export cancelled." else
                    "Couldn’t save all GPX files. Check storage and try again."
                _status.value = ExportStatus(message + if (removed) "" else " Discard any incomplete ZIP.")
                if (e is CancellationException) throw e
            }
        }
    }
}
