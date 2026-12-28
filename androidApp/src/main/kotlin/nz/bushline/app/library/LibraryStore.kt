package nz.bushline.app.library

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.download.DurableFiles
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.UserLayer
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.watch.WristWalk
import java.io.File
import java.io.FileOutputStream

enum class RouteSave { SAVED, CHANGED, FAILED }

/**
 * The user's own things: places and routes in one small JSON file written atomically, and finished
 * recordings read straight from their journals, which stay the single source of truth.
 */
class LibraryStore(
    private val dir: File,
    private val recordings: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val disk: DurableFiles = DurableFiles(),
    /** Journal currently being written; never listed or deleted from here. */
    private val active: () -> String?,
) {
    private val files = RouteFiles(dir, disk)
    private val tracks = RecordingFiles(recordings)
    private val wrist = WristNotes(File(dir, "watch.txt"), disk)

    /** Open only the requested shape. Must run on a worker thread. */
    fun open(entry: SavedRoute): SavedRoute = files.open(entry)
    fun open(entry: RecordingSummary, checkActive: () -> Unit = {}): RecordingSummary = tracks.open(entry, checkActive)

    private val _state = MutableStateFlow(LibraryFile())
    val state: StateFlow<LibraryFile> = _state.asStateFlow()
    private val _walks = MutableStateFlow<List<RecordingSummary>>(emptyList())
    val walks: StateFlow<List<RecordingSummary>> = _walks.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    /** True once the file has been read (or found unreadable), so callers can compare against it. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val _listed = MutableStateFlow(false)
    /** True once the walks have been looked through as well. It stays false if either could not be read. */
    val listed: StateFlow<Boolean> = _listed.asStateFlow()
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    /** Set when an existing file couldn't be read; it is then never overwritten. */
    @Volatile var readOnly = false
        private set

    fun start() = scope.launch(io) {
        dir.mkdirs()
        runCatching { files.read() }
            .onSuccess { _state.value = it }
            .onFailure {
                readOnly = true
                _problem.value = "Couldn't read saved places and routes. Your data is unchanged."
            }
        runCatching { wrist.read() }.onFailure { Log.w(TAG, "Cannot read what came from a watch", it) }
        // Of a process that ended while it wrote them.
        recordings.listFiles { f -> f.extension == PART }?.forEach { File(recordings, "${it.nameWithoutExtension}.title").delete(); it.delete() }
        _loaded.value = true
        rescanWalks()
    }

    /** Applies [change] and persists it; a failed write keeps the previous file and says so. [done] runs on the main thread. */
    fun update(done: (Boolean) -> Unit = {}, change: (LibraryFile) -> LibraryFile) = scope.launch(io) {
        loaded.first { it }
        val ok = write(change = change)
        withContext(Dispatchers.Main) { done(ok) }
    }

    /** Compare and write on the same serial dispatcher. This protects a route being edited from
     * overwriting a later rename, or resurrecting it if the user deleted it elsewhere. */
    suspend fun saveRoute(route: SavedRoute, baseUpdated: Long?): RouteSave = withContext(io) {
        loaded.first { it }
        if (readOnly) return@withContext RouteSave.FAILED
        val current = _state.value.routes.firstOrNull { it.id == route.id }
        if (current?.updatedMillis != baseUpdated) return@withContext RouteSave.CHANGED
        val saved = write { f -> f.copy(routes = f.routes.filterNot { it.id == route.id } + route) }
        if (saved) RouteSave.SAVED else RouteSave.FAILED
    }

    /** Only the corners belong to this edit. Keep intervening renames,
     * visibility and opacity changes, and never recreate a removed image. */
    suspend fun alignImage(base: UserLayer, corners: List<LatLon>): Boolean = withContext(io) {
        loaded.first { it }
        if (readOnly || base.kind != UserLayer.Kind.IMAGE || !validImageCorners(corners)) return@withContext false
        val layer = _state.value.layers.firstOrNull { it.id == base.id } ?: return@withContext false
        if (layer.kind != UserLayer.Kind.IMAGE || layer.file != base.file || layer.corners != base.corners) return@withContext false
        val updated = layer.copy(corners = corners.map(Pt::of))
        write { f -> f.copy(layers = f.layers.map { if (it.id == layer.id) updated else it }) }
    }

    private fun write(quiet: Boolean = false, change: (LibraryFile) -> LibraryFile): Boolean {
        if (readOnly) return false
        try {
            val next = change(_state.value)
            wrist.bury(_state.value.routes.map { it.id } - next.routes.mapTo(HashSet()) { it.id })
            _state.value = files.write(next)
            return true
        } catch (e: Exception) {
            if (!quiet) _problem.value = "Couldn't save: this device's storage refused the write."
            return false
        }
    }

    /** What a watch tells this Library apart from others by. Null until it has been asked to [count] itself. */
    val number: Int? get() = wrist.number
    suspend fun count() { withContext(io) { runCatching { wrist.count() }.onFailure { Log.w(TAG, "Cannot keep a number for the watch", it) } } }

    /** Whether something from a watch is here, or was until the user deleted it. */
    suspend fun has(id: String): Boolean = withContext(io) { had(id) }
    private fun had(id: String) = journal(id).exists() || id in wrist.gone || _state.value.routes.any { it.id == id }
    private fun journal(id: String) = File(recordings, "$id.btrack")

    /** Adds a route from a watch. True once it is on the disk, or was before. */
    suspend fun takeRoute(route: SavedRoute): Boolean = withContext(io) { had(route.id) || write(quiet = true) { f -> f.copy(routes = f.routes + route) } }

    /**
     * Adds a walk that a watch recorded from [started] on, in seconds. True once it is on the disk, or was before. It gets
     * its name last, so that there is all of it or nothing. The recording under way has files of its own.
     */
    suspend fun takeWalk(started: Long, walk: WristWalk): Boolean = withContext(io) {
        val id = WristThings.walkId(started)
        if (had(id)) return@withContext true
        val part = File(recordings, "$id.$PART")
        val title = File(recordings, "$id.title")
        try {
            recordings.mkdirs()
            WristThings.write(part, id, started, walk)
            disk.write(title, walk.name.replace('\n', ' ').trim().ifEmpty { "Walk" }.toByteArray())
            disk.move(part, journal(id))
        } catch (e: Exception) {
            Log.w(TAG, "Cannot keep a walk from the watch", e)
            if (!journal(id).exists()) { part.delete(); title.delete() }
            return@withContext false
        }
        runCatching { tracks.summary(journal(id)) }.getOrNull()?.let { new -> _walks.value = (_walks.value + new).sortedByDescending { it.startedMillis } }
        true
    }

    fun rescanWalks() = scope.launch(io) {
        val skip = active()
        val journals = recordings.listFiles { f -> f.extension == "btrack" }
        if (journals == null && recordings.exists()) {
            if (!readOnly) _problem.value = "Couldn't list recorded walks. Check the phone’s storage."
            return@launch
        }
        var damaged = false
        _walks.value = journals.orEmpty().asSequence()
            .filter { it.nameWithoutExtension != skip }
            .mapNotNull { file ->
                runCatching { tracks.summary(file) }.onFailure { damaged = true }.getOrNull()
            }.sortedByDescending { it.startedMillis }.toList()
        _listed.value = !readOnly
        if (damaged && !readOnly) _problem.value = "Some walks couldn't be read. Their files are still on your phone."
    }

    fun deleteWalk(id: String) = scope.launch(io) {
        if (id == active() || !RecordingFiles.validId(id)) return@launch
        // Before it goes, or it could come again. A full disk must not keep it here, though.
        runCatching { wrist.bury(listOf(id)) }
        val file = File(recordings, "$id.btrack")
        if (file.exists() && (!file.isFile || !file.delete())) {
            _problem.value = "Couldn't delete this walk. Check the phone’s storage."
            return@launch
        }
        tracks.forget(id)
        File(recordings, "$id.title").delete()
        _walks.value = _walks.value.filterNot { it.id == id }
    }

    /** A walk's name lives beside its journal, so the journal itself is never rewritten. */
    fun renameWalk(id: String, title: String) = scope.launch(io) {
        val name = title.replace('\n', ' ').trim()
        // A rename saved as its page closes can arrive after the walk was deleted; it must not leave a stray title.
        if (!RecordingFiles.validId(id) || id == active() || name.isEmpty() || !File(recordings, "$id.btrack").isFile) return@launch
        val ok = runCatching {
            val tmp = File(recordings, "$id.title~tmp")
            FileOutputStream(tmp).use { it.write(name.toByteArray()); it.fd.sync() }
            check(tmp.renameTo(File(recordings, "$id.title")))
        }.isSuccess
        if (ok) _walks.value = _walks.value.map { if (it.id == id) it.copy(title = name) else it }
        else _problem.value = "Couldn't save: this device's storage refused the write."
    }

    private companion object {
        const val TAG = "Library"
        /** A recording that is still being written, from a watch. */
        const val PART = "part"
    }
}
