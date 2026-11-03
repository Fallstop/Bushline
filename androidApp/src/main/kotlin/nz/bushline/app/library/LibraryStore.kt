package nz.bushline.app.library

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.plan.LibraryCodec
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream

/**
 * The user's own things: places and routes in one small JSON file written atomically, and finished
 * recordings read straight from their journals, which stay the single source of truth.
 */
class LibraryStore(
    private val dir: File,
    private val recordings: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Journal currently being written; never listed or deleted from here. */
    private val active: () -> String?,
) {
    private val file = File(dir, "library.json")
    private val _state = MutableStateFlow(LibraryFile())
    val state: StateFlow<LibraryFile> = _state.asStateFlow()
    private val _walks = MutableStateFlow<List<RecordingSummary>>(emptyList())
    val walks: StateFlow<List<RecordingSummary>> = _walks.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    /** True once the file has been read (or found unreadable), so callers can compare against it. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    /** Set when an existing file couldn't be read; it is then never overwritten. */
    @Volatile var readOnly = false
        private set

    fun start() = scope.launch(io) {
        dir.mkdirs()
        _state.value = runCatching { if (file.isFile) LibraryCodec.decode(file.readText()) else LibraryFile() }
            .getOrElse { readOnly = true; _problem.value = "Your saved places and routes couldn't be read. Nothing was changed."; _loaded.value = true; return@launch }
        _loaded.value = true
        rescanWalks()
    }

    /** Applies [change] and persists it; a failed write keeps the previous file and says so. [done] runs on the main thread. */
    fun update(done: (Boolean) -> Unit = {}, change: (LibraryFile) -> LibraryFile) = scope.launch(io) {
        val ok = write(change)
        withContext(Dispatchers.Main) { done(ok) }
    }

    private fun write(change: (LibraryFile) -> LibraryFile): Boolean {
        if (readOnly) return false
        val next = change(_state.value)
        try {
            val tmp = File(dir, "library.json~tmp")
            FileOutputStream(tmp).use { it.write(LibraryCodec.encode(next).toByteArray()); it.fd.sync() }
            check(tmp.renameTo(file))
            _state.value = next
            return true
        } catch (e: Exception) {
            _problem.value = "Couldn't save: this device's storage refused the write."
            return false
        }
    }

    fun rescanWalks() = scope.launch(io) {
        val skip = active()
        _walks.value = (recordings.listFiles { f -> f.extension == "btrack" } ?: emptyArray())
            .filter { it.nameWithoutExtension != skip }
            .mapNotNull { f -> runCatching { summarise(f) }.getOrNull() }
            .sortedByDescending { it.startedMillis }
    }

    fun deleteWalk(id: String) = scope.launch(io) {
        if (id == active() || id.contains('/') || id.contains("..")) return@launch
        File(recordings, "$id.btrack").delete()
        File(recordings, "$id.title").delete()
        _walks.value = _walks.value.filterNot { it.id == id }
    }

    /** A walk's name lives beside its journal, so the journal itself is never rewritten. */
    fun renameWalk(id: String, title: String) = scope.launch(io) {
        val name = title.replace('\n', ' ').trim()
        // A rename saved as its page closes can arrive after the walk was deleted; it must not leave a stray title.
        if (id.contains('/') || id.contains("..") || name.isEmpty() || !File(recordings, "$id.btrack").isFile) return@launch
        val ok = runCatching {
            val tmp = File(recordings, "$id.title~tmp")
            FileOutputStream(tmp).use { it.write(name.toByteArray()); it.fd.sync() }
            check(tmp.renameTo(File(recordings, "$id.title")))
        }.isSuccess
        if (ok) _walks.value = _walks.value.map { if (it.id == id) it.copy(title = name) else it }
        else _problem.value = "Couldn't save: this device's storage refused the write."
    }

    private fun summarise(f: File): RecordingSummary? {
        val records = readJournal(f)
        val start = records.firstOrNull { it.kind == RecordKind.START } ?: return null
        val runs = mutableListOf(mutableListOf<RecordedPoint>())
        for (r in records) when (r.kind) {
            RecordKind.FIX -> r.fix?.let { runs.last().add(RecordedPoint(it.point, it.time.wallTimeMillis, it.horizontalAccuracyMetres)) }
            RecordKind.GAP, RecordKind.PAUSE -> if (runs.last().isNotEmpty()) runs.add(mutableListOf())
            else -> Unit
        }
        val title = File(f.parentFile, f.nameWithoutExtension + ".title").takeIf { it.isFile }?.readText()?.ifBlank { null } ?: "Walk"
        return RecordingSummary(f.nameWithoutExtension, title, start.time.wallTimeMillis, records.last().time.wallTimeMillis,
            runs.filter { it.isNotEmpty() }, records.any { it.kind == RecordKind.STOP })
    }

    /** Read-only twin of the writer's framing: an incomplete tail ends the read, a bad checksum fails it. */
    private fun readJournal(f: File): List<SessionRecord> = DataInputStream(f.inputStream().buffered()).use { input ->
        buildList {
            while (true) {
                val size = try { input.readInt() } catch (e: EOFException) { break }
                check(size in 1..SessionJournal.MAX_RECORD_BYTES)
                val bytes = ByteArray(size)
                try { input.readFully(bytes); check(input.readInt() == SessionJournal.crc(bytes)) } catch (e: EOFException) { break }
                add(SessionCodec.decode(bytes.toString(Charsets.UTF_8)))
            }
        }
    }
}
