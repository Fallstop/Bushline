package nz.bushline.app.gpx

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.BushlineApplication
import nz.bushline.shared.gpx.GpxLimits
import nz.bushline.shared.gpx.GpxProblem
import nz.bushline.shared.gpx.GpxReader
import nz.bushline.shared.gpx.GpxResult
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.gpx.ReceivedGpx
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

/**
 * Files on their way into Yours. Each import is a session: read, previewed, then saved or dropped.
 * Sessions live for the process only; nothing is written until the person taps Save.
 */
object GpxInbox {
    const val ACTION_OPEN = "nz.bushline.app.action.OPEN_GPX_IMPORT"
    const val EXTRA_ID = "nz.bushline.app.extra.IMPORT_ID"
    /** One share sheet can hand over any number of files; past this they are named but not read. */
    const val MAX_FILES = 20
    private const val KEEP_SESSIONS = 4
    private const val TAG = "BushlineGpx"
    val LIMITS = GpxLimits()

    data class Session(
        val id: String,
        val draft: ImportDraft? = null,
        val choice: ImportDraft.Choice? = null,
        val saving: Boolean = false,
        val problem: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _sessions = MutableStateFlow<Map<String, Session>>(emptyMap())
    val sessions: StateFlow<Map<String, Session>> = _sessions.asStateFlow()

    fun begin(): String = UUID.randomUUID().toString().also { id ->
        _sessions.update { (it + (id to Session(id))).entries.toList().takeLast(KEEP_SESSIONS).associate { e -> e.key to e.value } }
    }

    /** Only ids this process handed out are opened, whatever another app puts in an intent. */
    fun idFrom(intent: Intent?): String? =
        intent?.takeIf { it.action == ACTION_OPEN }?.getStringExtra(EXTRA_ID)?.takeIf { it in _sessions.value }

    /**
     * Reads every file's bytes now, while the sender's grant is certainly held, then parses them in
     * the background. Returns once the bytes are in memory.
     */
    suspend fun read(context: Context, id: String, uris: List<Uri>, text: String? = null) {
        val cr = context.applicationContext.contentResolver
        val received = withContext(Dispatchers.IO) {
            uris.take(MAX_FILES).map { load(cr, it) } + listOfNotNull(text?.let { Loaded(null, it.encodeToByteArray(), null) })
        }
        val skipped = (uris.size - MAX_FILES).coerceAtLeast(0)
        scope.launch {
            val started = System.nanoTime()
            val files = received.map { l -> ReceivedGpx(l.name, l.bytes?.size?.toLong() ?: 0, l.problem?.let { GpxResult.Failed(it) } ?: GpxReader.read(l.bytes!!, LIMITS)) }
            val parsed = System.nanoTime()
            val draft = ImportDraft(files)
            Log.i(TAG, "read ${files.size} file(s), ${files.sumOf { it.bytes }} bytes, ${draft.lines.sumOf { it.line.pointCount }} points: " +
                "parse ${(parsed - started) / 1_000_000} ms, draft ${(System.nanoTime() - parsed) / 1_000_000} ms")
            val existing = (context.applicationContext as BushlineApplication).graph.library.state.value
            set(id) { it.copy(draft = draft, choice = draft.initial(existing),
                problem = if (skipped > 0) "Bushline reads up to $MAX_FILES files at once; $skipped more were left out." else null) }
        }
    }

    /** For files picked inside Bushline, whose grant lasts as long as the app's own activity. */
    fun readLater(context: Context, id: String, uris: List<Uri>) { scope.launch { read(context, id, uris) } }

    fun choose(id: String, change: (ImportDraft.Choice) -> ImportDraft.Choice) = set(id) { s -> s.copy(choice = s.choice?.let(change)) }

    fun discard(id: String) = _sessions.update { it - id }

    /** One write for everything chosen; [done] runs on the main thread with what was saved, or null. */
    fun save(context: Context, id: String, done: (ImportDraft.Saved?) -> Unit) {
        val s = _sessions.value[id] ?: return done(null)
        val draft = s.draft ?: return
        val choice = s.choice ?: return
        if (s.saving) return
        val saved = draft.build(choice, System.currentTimeMillis()) { UUID.randomUUID().toString() }
        set(id) { it.copy(saving = true, problem = null) }
        val started = System.nanoTime()
        (context.applicationContext as BushlineApplication).graph.library.update({ ok ->
            Log.i(TAG, "saved ${saved.routes.size} route(s), ${saved.places.size} place(s): ok=$ok in ${(System.nanoTime() - started) / 1_000_000} ms")
            if (ok) discard(id) else set(id) { it.copy(saving = false, problem = "Couldn't save: this device's storage refused the write. Nothing was changed.") }
            done(saved.takeIf { ok })
        }) { f -> f.copy(routes = f.routes + saved.routes, places = f.places + saved.places) }
    }

    private fun set(id: String, change: (Session) -> Session) = _sessions.update { m -> m[id]?.let { m + (id to change(it)) } ?: m }

    private class Loaded(val name: String?, val bytes: ByteArray?, val problem: GpxProblem?)

    private fun load(cr: ContentResolver, uri: Uri): Loaded {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return Loaded(uri.lastPathSegment, null, GpxProblem.Unreadable("Bushline only opens files another app shares with it."))
        var name: String? = null
        var size: Long? = null
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
                    size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
                }
            }
        }
        val label = name ?: uri.lastPathSegment
        size?.takeIf { it > LIMITS.maxBytes }?.let { return Loaded(label, null, GpxProblem.TooLarge(it, LIMITS.maxBytes)) }
        return try {
            val bytes = cr.openInputStream(uri)?.use { input -> bounded(input) } ?: return Loaded(label, null, GpxProblem.Unreadable("the app that shared it sent nothing."))
            if (bytes.size > LIMITS.maxBytes) Loaded(label, null, GpxProblem.TooLarge(bytes.size.toLong(), LIMITS.maxBytes)) else Loaded(label, bytes, null)
        } catch (e: SecurityException) {
            Loaded(label, null, GpxProblem.Unreadable("the app that shared it no longer lets Bushline read it. Share it again."))
        } catch (e: FileNotFoundException) {
            Loaded(label, null, GpxProblem.Unreadable("it isn't there any more."))
        } catch (e: IOException) {
            Loaded(label, null, GpxProblem.Unreadable("reading it failed part-way."))
        }
    }

    /** Stops one byte past the limit, so an oversized stream is never held whole. */
    private fun bounded(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() <= LIMITS.maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), LIMITS.maxBytes + 1 - out.size()).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
