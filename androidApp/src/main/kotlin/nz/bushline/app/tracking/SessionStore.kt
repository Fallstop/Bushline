package nz.bushline.app.tracking

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.shared.tracking.FixRejection
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.ProgressCandidate
import nz.bushline.shared.tracking.ProjectionStatus
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TrackingClock
import java.io.File

/** What the follow strip and notification show. Progress is only ever from a MATCHED result. */
data class RecordingUi(
    val sessionId: String,
    val title: String,
    val state: SessionState,
    val section: SectionDefinition,
    val status: ProjectionStatus? = null,
    val lastAccepted: ProgressCandidate? = null,
    val lastFix: PositionFix? = null,
    val rejection: FixRejection? = null,
    val fixCount: Int = 0,
    val lastGap: GapReason? = null,
    /** Reopened after the app or device stopped mid-recording; nothing was recorded meanwhile. */
    val recovered: Boolean = false,
    val problem: String? = null,
) {
    val lengthMetres get() = section.endMetres - section.startMetres
}

/**
 * Owns the one open [RouteSessionRecorder] and its journal IO on a single [io] thread. The
 * foreground [TrackingService] starts and resumes sessions and feeds fixes; this store outlives
 * the service so a recovered, paused session can be shown before the user chooses to resume.
 */
class SessionStore(
    private val dir: File,
    private val clock: () -> TrackingClock,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val batch: JournalBatch = JournalBatch(),
    private val lossAfterMillis: Long = 35_000,
) {
    private val _state = MutableStateFlow<RecordingUi?>(null)
    val state: StateFlow<RecordingUi?> = _state.asStateFlow()
    private var recorder: RouteSessionRecorder? = null
    private var pending: Pair<SectionDefinition, String>? = null
    private var lossCheck: Job? = null
    private val pointer get() = File(dir, "current")

    /** Reopens an unfinished recording once per process; reopen records the gap and leaves it paused. */
    fun recover() = scope.launch(io) {
        val lines = runCatching { pointer.readLines() }.getOrNull() ?: return@launch
        val file = File(dir, lines.firstOrNull().orEmpty())
        val title = lines.getOrNull(1) ?: "Recorded section"
        if (!file.isFile || file.parentFile != dir) { pointer.delete(); return@launch }
        // Without a boot identity, recovered elapsed times can't be compared: leave the session untouched.
        val c = runCatching { clock() }.getOrNull() ?: return@launch
        try {
            var ui: RecordingUi? = null
            var lastBoot: String? = null
            val r = RouteSessionRecorder.reopen(file, c, batch) { rec ->
                lastBoot = rec.time.bootId
                ui = when (rec.kind) {
                    RecordKind.START -> RecordingUi(rec.sessionId, title, SessionState.ACTIVE, rec.section!!)
                    RecordKind.FIX -> ui?.copy(lastFix = rec.fix, status = rec.projectionStatus, fixCount = ui!!.fixCount + 1,
                        lastAccepted = rec.progress ?: ui!!.lastAccepted)
                    RecordKind.GAP -> ui?.copy(lastGap = rec.gap)
                    else -> ui
                }
            }
            if (r.state == SessionState.STOPPED) { r.close(); pointer.delete(); return@launch }
            recorder = r
            val gap = if (lastBoot == c.now().bootId) GapReason.PROCESS_RESTART else GapReason.REBOOT
            _state.value = ui?.copy(state = r.state, recovered = true, lastGap = gap)
        } catch (e: Exception) {
            // Corrupt or locked journals fail closed; the file is kept as evidence and not retried.
            pointer.delete()
        }
    }

    /** The journal an unfinished session is writing, if any. */
    fun activeJournal(): String? = runCatching { pointer.readLines().firstOrNull()?.removeSuffix(".btrack") }.getOrNull()

    /** UI hands over the chosen section before starting the service (no large Binder extras). */
    @Synchronized fun prepare(section: SectionDefinition, title: String) { pending = section to title }

    /** Returns the callback token for this source run, or null if nothing could start. */
    suspend fun startPrepared(): Long? = withContext(io) {
        val (section, title) = synchronized(this@SessionStore) { pending.also { pending = null } } ?: return@withContext null
        try {
            recorder?.let { if (it.state != SessionState.STOPPED) it.stop(); it.close() }
            val r = RouteSessionRecorder.start(dir, nz.bushline.shared.tracking.TrackSection(section), clock(), batch)
            recorder = r
            writePointer(r.file, title)
            _state.value = RecordingUi(r.id, title, SessionState.ACTIVE, section)
            r.callbackToken()
        } catch (e: Exception) {
            _state.value = RecordingUi("", title, SessionState.STOPPED, section)
            failed("Recording couldn't start: this device couldn't save it.")
            null
        }
    }

    suspend fun resume(): Long? = withContext(io) {
        val r = recorder ?: return@withContext null
        if (r.state != SessionState.PAUSED) return@withContext if (r.state == SessionState.ACTIVE) r.callbackToken() else null
        guarded {
            r.resume()
            // A new run: the old match stays only as "last matched" until this run's first fix.
            _state.update { it?.copy(state = SessionState.ACTIVE, recovered = false, problem = null, status = null, rejection = null, lastGap = null) }
            r.callbackToken()
        }
    }

    suspend fun pause() = withContext(io) {
        val r = recorder ?: return@withContext
        if (r.state != SessionState.ACTIVE) return@withContext
        guarded {
            r.pause()
            r.flush()
            lossCheck?.cancel()
            _state.update { it?.copy(state = SessionState.PAUSED) }
        }
    }

    suspend fun stop() = withContext(io) {
        val r = recorder ?: return@withContext
        lossCheck?.cancel()
        runCatching { r.stop() }
        runCatching { r.close() }
        recorder = null
        pointer.delete()
        _state.update { it?.copy(state = SessionState.STOPPED, recovered = false) }
    }

    /** Clears the ended summary; the journal stays on the device. */
    fun dismiss() = scope.launch(io) { if (recorder == null) _state.value = null }

    fun accept(fix: PositionFix, token: Long) = scope.launch(io) {
        val r = recorder ?: return@launch
        val result = guarded { r.accept(fix, token) } ?: return@launch
        _state.update { ui ->
            ui ?: return@update null
            if (result.status == ProjectionStatus.REJECTED_FIX) ui.copy(rejection = result.rejection)
            else ui.copy(status = result.status, lastFix = fix, rejection = null, fixCount = ui.fixCount + 1,
                lastAccepted = result.accepted ?: ui.lastAccepted, lastGap = null)
        }
        if (result.status != ProjectionStatus.REJECTED_FIX) scheduleLossCheck(fix)
    }

    fun markGap(reason: GapReason) = scope.launch(io) {
        val r = recorder ?: return@launch
        if (r.state != SessionState.ACTIVE) return@launch
        guarded { r.markGap(reason) }
        _state.update { it?.copy(lastGap = reason) }
    }

    /** Silence is not reported by the platform; record the loss once no fix has arrived in time. */
    private fun scheduleLossCheck(fix: PositionFix) {
        lossCheck?.cancel()
        lossCheck = scope.launch {
            delay(lossAfterMillis)
            withContext(io) {
                val ui = _state.value
                if (ui?.state == SessionState.ACTIVE && ui.lastFix?.time == fix.time) {
                    guarded { recorder?.markGap(GapReason.LOST_FIX) }
                    _state.update { it?.copy(lastGap = GapReason.LOST_FIX) }
                }
            }
        }
    }

    /** A journal failure poisons the writer: stop collecting and say so rather than pretending. */
    private fun <T> guarded(block: () -> T): T? = try { block() } catch (e: Exception) {
        runCatching { recorder?.close() }
        recorder = null
        failed("Recording stopped: this device couldn't save it.")
        null
    }

    private fun failed(message: String) {
        lossCheck?.cancel()
        _state.update { it?.copy(state = SessionState.STOPPED, problem = message) }
        pointer.delete()
    }

    private fun writePointer(file: File, title: String) {
        // The title outlives the pointer so the library can name finished recordings.
        File(dir, file.nameWithoutExtension + ".title").writeText(title.replace('\n', ' '))
        val tmp = File(dir, "current~tmp")
        tmp.outputStream().use { it.write("${file.name}\n${title.replace('\n', ' ')}".toByteArray()); it.fd.sync() }
        check(tmp.renameTo(pointer))
    }

    /** Test hook standing in for process death: releases the journal lock without recording a stop. */
    internal suspend fun closeForTest() = withContext(io) { recorder?.close(); recorder = null; lossCheck?.cancel() }
}
