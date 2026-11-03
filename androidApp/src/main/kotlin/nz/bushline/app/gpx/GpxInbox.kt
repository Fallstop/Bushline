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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.BushlineApplication
import nz.bushline.shared.format.Units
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
    /** Types the system picker offers; apps label .gpx inconsistently, so XML and binary are included. */
    val PICK_TYPES = arrayOf("application/gpx+xml", "application/x-gpx+xml", "application/xml", "text/xml", "application/octet-stream")
    /**
     * Imported points kept in Yours in total. They all live in library.json, which is read at every
     * start and rewritten on every change; a 90,000-point import made it 6 MB.
     */
    const val MAX_HELD_POINTS = 300_000

    private fun tooMany(held: Int, adding: Int): String? = if (held + adding <= MAX_HELD_POINTS) null else
        "Yours already holds ${Units.number(held.toDouble())} imported points, and this adds ${Units.number(adding.toDouble())}. " +
            "Bushline keeps them under ${Units.number(MAX_HELD_POINTS.toDouble())}, because they all sit in one file it reads at every start " +
            "and rewrites on every change. Delete an imported route first, or keep fewer lines."

    private fun importedPoints(routes: List<nz.bushline.shared.plan.SavedRoute>) =
        routes.sumOf { r -> r.legs.sumOf { if (it.mode == nz.bushline.shared.plan.LegMode.IMPORTED) it.points.size else 0 } }

    /** Bytes held at once for one import, across all its files. */
    const val MAX_TOTAL_BYTES = 50L * 1024 * 1024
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
            var budget = MAX_TOTAL_BYTES
            val files = uris.take(MAX_FILES).map { uri ->
                if (budget <= 0) Loaded(name(cr, uri), null, GpxProblem.Unreadable("the files before it already fill this import. Open it on its own."))
                else load(cr, uri, budget).also { budget -= it.bytes?.size ?: 0 }
            }
            (files + listOfNotNull(text?.let { Loaded(null, it.encodeToByteArray(), null) })).toMutableList()
        }
        val skipped = (uris.size - MAX_FILES).coerceAtLeast(0)
        val library = (context.applicationContext as BushlineApplication).graph.library
        scope.launch {
            val started = System.nanoTime()
            val draft = try {
                ImportDraft(parseEach(received))
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "import failed", e)
                val why = if (e is OutOfMemoryError) "it needs more memory than this phone could give." else "something in it couldn't be handled."
                ImportDraft(received.map { ReceivedGpx(it.name, 0, GpxResult.Failed(GpxProblem.Unreadable(why))) })
            }
            Log.i(TAG, "read ${draft.files.size} file(s), ${draft.files.sumOf { it.bytes }} bytes, " +
                "${draft.lines.sumOf { it.line.pointCount }} points in ${(System.nanoTime() - started) / 1_000_000} ms")
            // Compared against what is already in Yours, which on a cold start may still be loading.
            library.loaded.first { it }
            set(id) { it.copy(draft = draft, choice = draft.initial(library.state.value),
                problem = if (skipped > 0) "Bushline reads up to $MAX_FILES files at once; $skipped more were left out." else null) }
        }
    }

    /** One file at a time, letting go of each file's bytes once read; the per-file limits also hold across the import. */
    private fun parseEach(received: MutableList<Loaded>): List<ReceivedGpx> {
        var points = 0
        var lines = 0
        var places = 0
        var segments = 0
        return received.indices.map { i ->
            val l = received[i]
            received[i] = Loaded(l.name, null, l.problem)
            val result = l.problem?.let { GpxResult.Failed(it) } ?: GpxReader.read(l.bytes!!, LIMITS)
            val f = (result as? GpxResult.Read)?.file
            val p = f?.lines?.sumOf { it.pointCount } ?: 0
            val segs = f?.lines?.sumOf { it.segments.size } ?: 0
            val over = when {
                f == null -> null
                points + p > LIMITS.maxPoints -> GpxProblem.TooManyTogether(LIMITS.maxPoints)
                lines + f.lines.size > LIMITS.maxLines -> GpxProblem.TooManyTogether(LIMITS.maxLines, "tracks and routes")
                places + f.waypoints.size > LIMITS.maxWaypoints -> GpxProblem.TooManyTogether(LIMITS.maxWaypoints, "waypoints")
                segments + segs > LIMITS.maxSegments -> GpxProblem.TooManyTogether(LIMITS.maxSegments, "track segments")
                else -> null
            }
            if (f != null && over == null) { points += p; lines += f.lines.size; places += f.waypoints.size; segments += segs }
            ReceivedGpx(l.name, l.bytes?.size?.toLong() ?: 0, over?.let { GpxResult.Failed(it) } ?: result)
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
        val library = (context.applicationContext as BushlineApplication).graph.library
        if (library.readOnly) return set(id) { it.copy(problem = "Your saved places and routes couldn't be read, so nothing can be added to them. Nothing was changed.") }
        val adding = importedPoints(saved.routes)
        tooMany(importedPoints(library.state.value.routes), adding)?.let { why -> return set(id) { it.copy(problem = why) } }
        set(id) { it.copy(saving = true, problem = null) }
        val started = System.nanoTime()
        // Checked again inside the write, which sees any other import saved meanwhile.
        var refused: String? = null
        library.update({ ok ->
            Log.i(TAG, "saved ${saved.routes.size} route(s), ${saved.places.size} place(s): ok=$ok refused=${refused != null} in ${(System.nanoTime() - started) / 1_000_000} ms")
            val problem = refused ?: "Couldn't save: this device's storage refused the write. Nothing was changed.".takeUnless { ok }
            if (problem == null) discard(id) else set(id) { it.copy(saving = false, problem = problem) }
            done(saved.takeIf { problem == null })
        }) { f ->
            refused = tooMany(importedPoints(f.routes), adding)
            if (refused != null) f else f.copy(routes = f.routes + saved.routes, places = f.places + saved.places)
        }
    }

    private fun set(id: String, change: (Session) -> Session) = _sessions.update { m -> m[id]?.let { m + (id to change(it)) } ?: m }

    private class Loaded(val name: String?, val bytes: ByteArray?, val problem: GpxProblem?)

    private fun name(cr: ContentResolver, uri: Uri): String? = runCatching {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()?.let { if (it.length > 200) it.take(199) + "…" else it } ?: uri.lastPathSegment?.takeLast(200)

    /** Reads at most [budget] bytes (and never past one file's limit); a sender's provider may throw anything. */
    private fun load(cr: ContentResolver, uri: Uri, budget: Long): Loaded {
        val label = name(cr, uri)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return Loaded(label, null, GpxProblem.Unreadable("Bushline only opens files another app shares with it."))
        val cap = minOf(LIMITS.maxBytes, budget)
        val size = runCatching { cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null } }.getOrNull()
        size?.takeIf { it > cap }?.let { return Loaded(label, null, tooBig(it, cap)) }
        return try {
            val bytes = cr.openInputStream(uri)?.use { input -> bounded(input, cap) } ?: return Loaded(label, null, GpxProblem.Unreadable("the app that shared it sent nothing."))
            if (bytes.size > cap) Loaded(label, null, tooBig(bytes.size.toLong(), cap)) else Loaded(label, bytes, null)
        } catch (e: SecurityException) {
            Loaded(label, null, GpxProblem.Unreadable("the app that shared it no longer lets Bushline read it. Share it again."))
        } catch (e: FileNotFoundException) {
            Loaded(label, null, GpxProblem.Unreadable("it isn't there any more."))
        } catch (e: IOException) {
            Loaded(label, null, GpxProblem.Unreadable("reading it failed part-way."))
        } catch (e: Exception) {
            Loaded(label, null, GpxProblem.Unreadable("the app that shared it refused to hand it over."))
        } catch (e: OutOfMemoryError) {
            Loaded(label, null, GpxProblem.Unreadable("it needs more memory than this phone could give."))
        }
    }

    private fun tooBig(bytes: Long, cap: Long) = if (cap >= LIMITS.maxBytes) GpxProblem.TooLarge(bytes, cap)
        else GpxProblem.Unreadable("with the files before it, this import would pass ${Units.bytes(MAX_TOTAL_BYTES)}. Open it on its own.")

    /** Stops one byte past [cap], so an oversized stream is never held whole. */
    private fun bounded(input: java.io.InputStream, cap: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() <= cap) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), cap + 1 - out.size()).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
