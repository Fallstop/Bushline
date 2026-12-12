package nz.bushline.app.doc

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import nz.bushline.app.tileapi.DatasetStore
import nz.bushline.app.tileapi.VerifiedDataset
import nz.bushline.app.tileapi.VerifiedRelease
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Publishes the `doc-guide` dataset like [DocRepository] does the DOC snapshot: the current release's
 * once verified, else the last one installed. It waits for [after] (DOC's own load), so the map's DOC
 * data and first paint never wait for it, and nothing it does can change what DOC shows.
 */
class DocGuideRepository(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val releases: Flow<VerifiedRelease?>,
    private val store: DatasetStore,
    private val after: Flow<Boolean>,
    /** A newer guide replaces an installed one only on such a network; with none installed, any network will do. */
    private val unmetered: () -> Boolean = { true },
) {
    private val current = MutableStateFlow<DocGuide?>(null)
    val guide: StateFlow<DocGuide?> = current.asStateFlow()

    fun start() {
        scope.launch(io) {
            after.first { it }
            load("stored") {
                nz.bushline.app.Perf.span("guide.verify") { store.installed(DATASET) }?.let {
                    nz.bushline.app.Perf.span("guide.parse") { guide(it) }
                }
            }
            releases.mapNotNull { r -> r?.datasets?.firstOrNull { it.dataset.id == DATASET } }
                .collect { if (it.dataset.revision != current.value?.revision && (current.value == null || unmetered())) install(it) }
        }
    }

    private fun install(v: VerifiedDataset) = load("release") { store.install(v, accept = ::guide) }

    private fun load(what: String, read: () -> DocGuide?) {
        try {
            read()?.let { current.value = it; nz.bushline.app.Perf.mark("guide.published ($what)") }
        } catch (e: Exception) {
            Log.w(TAG, "Loading the $what DOC guide failed", e)
        }
    }

    companion object {
        const val DATASET = "doc-guide"

        /** The descriptor's `doc-alerts` source `acquiredAt`: when the release's alerts were last fetched. */
        fun alertsAcquiredAt(d: nz.bushline.shared.tileapi.Dataset): String? = runCatching {
            d.original["sources"]?.jsonArray?.firstOrNull { it.jsonObject["id"]?.jsonPrimitive?.content == "doc-alerts" }
                ?.jsonObject?.get("acquiredAt")?.jsonPrimitive?.content
        }.getOrNull()
        private const val TAG = "DocGuideRepository"

        fun guide(installed: DatasetStore.Installed): DocGuide {
            val files = installed.files
            require(files.keys.any { it in DocGuide.POINT_FILES }) { "DOC guide has no huts, campsites or walks" }
            val d = installed.dataset
            return DocGuide.read(files, files["alerts"], d.revision, d.snapshotDate, d.attribution, alertsAcquiredAt(d), installed.index)
        }
    }
}
