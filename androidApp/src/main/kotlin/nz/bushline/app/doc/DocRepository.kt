package nz.bushline.app.doc

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import nz.bushline.app.tileapi.DatasetStore
import nz.bushline.app.tileapi.VerifiedDataset
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.doc.DocFeatures

/** Which DOC files a snapshot came from: the key of the map's slim copies of them. */
data class DocFilesRef(val revision: String, val tracksFile: java.io.File)

/**
 * Publishes the national DOC snapshot from Bushline's server: the current release's when it has
 * been fetched and verified, else the last one installed on this device, else nothing. Downloads
 * and parsing run on [io].
 */
class DocRepository(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val releases: Flow<VerifiedRelease?>,
    private val store: DatasetStore,
) {
    private val national = MutableStateFlow<DocSnapshot?>(null)
    val snapshot: StateFlow<DocSnapshot?> = national.asStateFlow()
    private val storedFiles = MutableStateFlow<DocFilesRef?>(null)
    /**
     * The stored snapshot's identity once its files verify, before the slower parse: enough for the map to
     * draw the slim copies it wrote last time. Cleared if the parse then fails.
     */
    val stored: StateFlow<DocFilesRef?> = storedFiles.asStateFlow()
    private val checkedFlow = MutableStateFlow(false)
    /** True once the stored snapshot has been looked for, so a null [snapshot] means absent, not loading. */
    val checked: StateFlow<Boolean> = checkedFlow.asStateFlow()

    fun start() {
        scope.launch(io) {
            load("stored") {
                nz.bushline.app.Perf.span("doc.verify") { store.installed(DATASET) }?.let { installed ->
                    installed.files["tracks"]?.let { storedFiles.value = DocFilesRef(installed.dataset.revision, it) }
                    nz.bushline.app.Perf.span("doc.parse") { snapshot(installed) }
                }
            }
            if (national.value == null) storedFiles.value = null
            checkedFlow.value = true
            runCatching { store.prune() }.onFailure { Log.w(TAG, "Pruning DOC files failed", it) }
            // Every refresh retries a dataset that failed to download, e.g. while offline.
            releases.mapNotNull { r -> r?.datasets?.firstOrNull { it.dataset.id == DATASET } }
                .collect { if (it.dataset.revision != national.value?.revision) install(it) }
        }
    }

    private fun install(v: VerifiedDataset) = load("release") { store.install(v, ::snapshot) }

    private fun load(what: String, parsed: () -> DocSnapshot?) {
        try {
            parsed()?.let { national.value = it; nz.bushline.app.Perf.mark("doc.published ($what)") }
        } catch (e: Exception) {
            // Keep whatever is already shown: a failed update must not drop working offline data.
            Log.w(TAG, "Loading the $what DOC snapshot failed", e)
        }
    }

    companion object {
        const val DATASET = "doc"
        private const val TAG = "DocRepository"

        /** Requires tracks and huts; campsites are optional so older descriptors still load. */
        fun snapshot(installed: DatasetStore.Installed): DocSnapshot {
            val files = installed.files
            val tracks = requireNotNull(files["tracks"]) { "DOC dataset has no tracks" }
            val huts = requireNotNull(files["huts"]) { "DOC dataset has no huts" }
            val campsites = files["campsites"]
            val d = installed.dataset
            return DocSnapshot(
                tracks = DocFeatures.parseTracks(tracks.readBytes()),
                huts = DocFeatures.parseHuts(huts.readBytes()),
                campsites = campsites?.let { DocFeatures.parseCampsites(it.readBytes()) }.orEmpty(),
                tracksFile = tracks, hutsFile = huts, campsitesFile = campsites,
                revision = d.revision, snapshotDate = d.snapshotDate, attribution = d.attribution,
            )
        }
    }
}
