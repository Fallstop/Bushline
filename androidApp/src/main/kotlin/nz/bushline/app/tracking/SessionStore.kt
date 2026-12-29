package nz.bushline.app.tracking

import kotlinx.coroutines.CompletableDeferred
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
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.FixRejection
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.ProgressCandidate
import nz.bushline.shared.tracking.ProjectionStatus
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TrackSection
import nz.bushline.shared.tracking.TrackingClock
import nz.bushline.shared.tracking.WalkTrail
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.RecordedPoint
import java.io.File

/**
 * What the live panel and notification show. Progress is only ever from a MATCHED result. A walk
 * recorded without a route has no [section], so it never has a status, progress or an off-route state.
 */
data class RecordingUi(
    val sessionId: String,
    val title: String,
    val state: SessionState,
    val section: SectionDefinition?,
    val status: ProjectionStatus? = null,
    val lastAccepted: ProgressCandidate? = null,
    val lastFix: PositionFix? = null,
    val rejection: FixRejection? = null,
    val fixCount: Int = 0,
    val lastGap: GapReason? = null,
    /** Reopened after the app or device stopped mid-recording; nothing was recorded meanwhile. */
    val recovered: Boolean = false,
    val problem: String? = null,
    /** When the recording started; elapsed time is measured from here. */
    val started: ClockReading? = null,
    /** Walked so far, measured within runs only, exactly as the saved walk will be. */
    val walkedMetres: Double = 0.0,
    val trail: List<List<LatLon>> = emptyList(),
    /** Started or resumed, and no position recorded since: an earlier [lastFix] says nothing about now. */
    val awaitingFix: Boolean = false,
    /** Nearest distance when the current reliable position is outside the route corridor. */
    val offRouteMetres: Double? = null,
) {
    val following get() = section != null
    val lengthMetres get() = section?.let { it.endMetres - it.startMetres } ?: 0.0

    /** Whether nothing but the time of the last position has changed since [last], as while one rests. */
    fun onlyLater(last: RecordingUi) = copy(lastFix = lastFix?.copy(time = last.lastFix?.time ?: lastFix.time)) == last
}

/** What [SessionStore.startPrepared] starts. [nameAt] names a routeless walk from its first position, if it can. */
private class Prepared(val section: SectionDefinition?, val title: String, val nameAt: ((LatLon) -> String?)?)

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
    private var pending: Prepared? = null
    private var walked = WalkTrail()
    /** Still waiting for a first position to name the walk by. */
    private var nameAt: ((LatLon) -> String?)? = null
    private var lossCheck: Job? = null
    private val pointer get() = File(dir, "current")
    private val looked = CompletableDeferred<Unit>()
    /** Done once [recover] has looked for an unfinished recording. Until then, that [state] has none says nothing. */
    val settled: Job get() = looked

    /** Reopens an unfinished recording once per process; reopen records the gap and leaves it paused. */
    fun recover() = scope.launch(io) { reopen() }.apply { invokeOnCompletion { looked.complete(Unit) } }

    private fun reopen() {
        val lines = runCatching { pointer.readLines() }.getOrNull() ?: return
        val file = File(dir, lines.firstOrNull().orEmpty())
        val title = lines.getOrNull(1) ?: "Walk"
        if (!file.isFile || file.parentFile != dir) { pointer.delete(); return }
        // Without a boot identity, recovered elapsed times can't be compared: leave the session untouched.
        val c = runCatching { clock() }.getOrNull() ?: return
        try {
            var ui: RecordingUi? = null
            var lastBoot: String? = null
            val replayed = WalkTrail()
            val r = RouteSessionRecorder.reopen(file, c, batch) { rec ->
                lastBoot = rec.time.bootId
                replayed.take(rec)
                ui = when (rec.kind) {
                    RecordKind.START -> RecordingUi(rec.sessionId, title, SessionState.ACTIVE, rec.section, started = rec.time)
                    RecordKind.FIX -> ui?.copy(lastFix = rec.fix, status = rec.projectionStatus, fixCount = ui!!.fixCount + 1,
                        lastAccepted = rec.progress ?: ui!!.lastAccepted)
                    RecordKind.GAP -> ui?.copy(lastGap = rec.gap)
                    else -> ui
                }
            }
            if (r.state == SessionState.STOPPED) { r.close(); pointer.delete(); return }
            attach(r, replayed)
            val gap = if (lastBoot == c.now().bootId) GapReason.PROCESS_RESTART else GapReason.REBOOT
            _state.value = ui?.copy(state = r.state, recovered = true, lastGap = gap)?.withTrail()
        } catch (e: Exception) {
            // Corrupt or locked journals fail closed; the file is kept as evidence and not retried.
            pointer.delete()
        }
    }

    /** The journal an unfinished session is writing, if any. */
    fun activeJournal(): String? = runCatching { pointer.readLines().firstOrNull()?.removeSuffix(".btrack") }.getOrNull()

    /** UI hands over the chosen section before starting the service (no large Binder extras). */
    @Synchronized fun prepare(section: SectionDefinition, title: String) { pending = Prepared(section, title, null) }

    /** A walk with no route. Until its first position, [title] stands; then [nameAt] may give a better one. */
    @Synchronized fun prepareWalk(title: String, nameAt: ((LatLon) -> String?)? = null) { pending = Prepared(null, title, nameAt) }

    /** Returns the callback token for this source run, or null if nothing could start. */
    suspend fun startPrepared(): Long? = withContext(io) {
        val p = synchronized(this@SessionStore) { pending.also { pending = null } } ?: return@withContext null
        val (section, title) = p.section to p.title
        // A second tap that arrives after the first start must not end that walk and begin an empty one.
        if (recorder?.state.let { it == SessionState.ACTIVE || it == SessionState.PAUSED }) return@withContext null
        try {
            val r = RouteSessionRecorder.start(dir, section?.let(::TrackSection), clock(), batch)
            try { writePointer(r.file, title) } catch (e: Exception) {
                // Never held, it would block the next start; never begun, it would be listed as an empty walk.
                runCatching { r.close() }
                r.file.delete()
                File(dir, r.file.nameWithoutExtension + ".title").delete()
                throw e
            }
            attach(r, WalkTrail())
            nameAt = p.nameAt
            _state.value = RecordingUi(r.id, title, SessionState.ACTIVE, section, started = r.started, awaitingFix = true)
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
            _state.update { it?.copy(state = SessionState.ACTIVE, recovered = false, problem = null, status = null, rejection = null, lastGap = null,
                awaitingFix = true) }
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
        nameAt = null
        val stopped = runCatching { r.stop() }.isSuccess
        val closed = runCatching { r.close() }.isSuccess
        recorder = null
        walked = WalkTrail()
        pointer.delete()
        _state.update { it?.copy(state = SessionState.STOPPED, recovered = false,
            problem = if (stopped && closed) it.problem else "Couldn't finish saving. Check the last saved position in Library.") }
    }

    /** Clears the ended summary; the journal stays on the device. */
    fun dismiss() = scope.launch(io) { if (recorder == null) _state.value = null }

    fun accept(fix: PositionFix, token: Long) = scope.launch(io) {
        val r = recorder ?: return@launch
        val result = guarded { r.accept(fix, token) } ?: return@launch
        _state.update { ui ->
            ui ?: return@update null
            if (result.resting) ui.copy(lastFix = ui.lastFix?.copy(time = fix.time), rejection = null)
            else if (!result.recorded) ui.copy(rejection = result.rejection)
            else ui.copy(status = result.status, lastFix = fix, rejection = null, fixCount = ui.fixCount + 1,
                lastAccepted = result.accepted ?: ui.lastAccepted, lastGap = null, awaitingFix = false,
                offRouteMetres = result.offRouteMetres).withTrail()
        }
        if (result.rejection == null) scheduleLossCheck(fix)
        if (result.recorded) nameAt?.let { name -> nameAt = null; name(fix.point)?.let { retitle(r, it) } }
    }

    /** The walk under way so far, with its times: runs that a gap or a pause ends. */
    suspend fun runs(): List<List<RecordedPoint>> = withContext(io) { walked.runs() }

    private fun attach(r: RouteSessionRecorder, replayed: WalkTrail) {
        recorder = r
        walked = replayed
        r.onAppend = walked::take
    }

    private fun RecordingUi.withTrail() = copy(walkedMetres = walked.metres, trail = walked.positions())

    /** A better name from where the walk began; a failed write keeps the first name rather than stopping the walk. */
    private fun retitle(r: RouteSessionRecorder, title: String) {
        if (runCatching { writePointer(r.file, title) }.isSuccess) _state.update { it?.copy(title = title) }
    }

    /** A user can recover from a jump without pausing the service or accepting a guessed branch. */
    fun reanchor(sessionId: String) = scope.launch(io) {
        val r = recorder ?: return@launch
        val ui = _state.value ?: return@launch
        if (r.id != sessionId || r.state != SessionState.ACTIVE || ui.status != ProjectionStatus.DISCONTINUITY) return@launch
        guarded {
            r.markGap(GapReason.USER_REANCHOR)
            lossCheck?.cancel()
            _state.value = ui.copy(status = null, rejection = null, lastGap = null, awaitingFix = true)
        }
    }

    fun markGap(reason: GapReason) = scope.launch(io) {
        val r = recorder ?: return@launch
        if (r.state != SessionState.ACTIVE) return@launch
        guarded { r.markGap(reason) }
        _state.update { it?.copy(lastGap = reason) }
    }

    /** Silence is not reported by the platform; record the loss once no fix has arrived in time. At rest they go on arriving. */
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
