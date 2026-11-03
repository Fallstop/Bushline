package nz.bushline.app.doc

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nz.bushline.app.tileapi.DatasetStore
import nz.bushline.app.tileapi.VerifiedDataset
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.doc.DocFeatures

/**
 * Publishes the national DOC snapshot from Bushline's server: the current release's when it has
 * been fetched and verified, else the last one installed on this device, else [demo]. Downloads
 * and parsing run on [io].
 */
class DocRepository(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val releases: Flow<VerifiedRelease?>,
    private val store: DatasetStore,
    demo: Flow<DocSnapshot?>,
) {
    /** [checked] turns true once the stored snapshot has been looked for, in the same update that carries it. */
    private data class National(val checked: Boolean = false, val snapshot: DocSnapshot? = null)
    private val national = MutableStateFlow(National())

    // The demo waits until no stored snapshot is known to exist, so a cold start never flashes it first.
    val snapshot: StateFlow<DocSnapshot?> = combine(national, demo) { n, d -> n.snapshot ?: d.takeIf { n.checked } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    fun start() {
        scope.launch(io) {
            load("stored") { store.installed(DATASET) }
            national.update { it.copy(checked = true) }
            runCatching { store.prune() }.onFailure { Log.w(TAG, "Pruning DOC files failed", it) }
            // Every refresh retries a dataset that failed to download, e.g. while offline.
            releases.mapNotNull { r -> r?.datasets?.firstOrNull { it.dataset.id == DATASET } }
                .collect { if (it.dataset.revision != national.value.snapshot?.revision) install(it) }
        }
    }

    private fun install(v: VerifiedDataset) = load("release") { store.install(v) }

    private fun load(what: String, installed: () -> DatasetStore.Installed?) {
        try {
            installed()?.let { i -> snapshot(i).let { s -> national.update { it.copy(checked = true, snapshot = s) } } }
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
                tracks = DocFeatures.parseTracks(tracks.readText()),
                huts = DocFeatures.parseHuts(huts.readText()),
                campsites = campsites?.let { DocFeatures.parseCampsites(it.readText()) }.orEmpty(),
                tracksFile = tracks, hutsFile = huts, campsitesFile = campsites,
                revision = d.revision, snapshotDate = d.snapshotDate, attribution = d.attribution, demo = false,
            )
        }
    }
}
