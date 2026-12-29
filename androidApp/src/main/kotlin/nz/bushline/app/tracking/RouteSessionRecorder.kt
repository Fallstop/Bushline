package nz.bushline.app.tracking

import java.io.Closeable
import java.io.File
import java.util.UUID
import nz.bushline.shared.tracking.*

/**
 * What became of one fix. [status] is null for an accepted fix on a walk with no route to match against. One that is
 * [resting] only says that one is still where the last was recorded.
 */
data class FixOutcome(val status: ProjectionStatus?, val accepted: ProgressCandidate? = null, val rejection: FixRejection? = null,
                      val offRouteMetres: Double? = null, val resting: Boolean = false) {
    val recorded get() = status != ProjectionStatus.REJECTED_FIX && !resting
}

/**
 * Service-owned, serialized writer. No activity, application singleton, or upload dependencies.
 * A walk recorded without a route has no [section]: its fixes pass the same quality checks and are
 * journalled the same way, with no progress or projection status.
 */
class RouteSessionRecorder private constructor(
    val id: String,
    val file: File,
    private val journal: SessionJournal,
    private val clock: TrackingClock,
    val section: TrackSection?,
    /** The start record's time, which elapsed time and the saved walk's duration both count from. */
    val started: ClockReading,
    private val fixPolicy: FixPolicy,
    progressPolicy: ProgressPolicy?,
    initialState: SessionState,
) : Closeable {
    var state: SessionState = initialState
        private set
    private val progress = section?.let { SectionProgress(it, fixPolicy, checkNotNull(progressPolicy)) }
    /** Sees every record as it is appended, on the caller's thread; it must not call back into the recorder. */
    var onAppend: (SessionRecord) -> Unit = {}
    private var previous: PositionFix? = null
    /** The last one recorded in this run, as of the latest that found one still there. */
    private var lastInRun: PositionFix? = null
    private var closed = false
    private var gapOpen = false
    private var generation = 0L

    /** Capture when attaching a source; late callbacks from an earlier run cannot enter a resumed run. */
    @Synchronized fun callbackToken(): Long = generation

    /** Null when the fix was ignored: paused, stopped, closed, from an earlier run, or a poor one of where one is anyway. */
    @Synchronized fun accept(fix: PositionFix, token: Long): FixOutcome? {
        if (closed || state != SessionState.ACTIVE || token != generation) return null
        val now = clock.now()
        val rejection = fixPolicy.reject(fix, now, previous)
        if (rejection != null) {
            // If no better one follows, that is a loss like any silence.
            if ((rejection == FixRejection.POOR_ACCURACY || rejection == FixRejection.MISSING_ACCURACY) &&
                lastInRun?.let(fix::restingAt) != null) return null
            if (rejection != FixRejection.OUT_OF_ORDER) markGap(GapReason.REJECTED_FIX)
            return FixOutcome(ProjectionStatus.REJECTED_FIX, rejection = rejection)
        }
        lastInRun?.let {
            val still = fix.restingAt(it)
            if (it.time.bootId != fix.time.bootId) markGap(GapReason.REBOOT)
            else if (fix.time.elapsedNanos - it.time.elapsedNanos > fixPolicy.maxAgeNanos) markGap(GapReason.LOST_FIX)
            else if (still != null) {
                // Keeps the match along the route from growing old.
                progress?.update(still, now)
                previous = still
                lastInRun = still
                return FixOutcome(null, resting = true)
            }
            // Split the recorded line but keep the last trusted projection. A single jump
            // must not silently move the walker to another branch of the followed route.
            else if (fixPolicy.jump(it, fix)) write(RecordKind.GAP, GapReason.POSITION_JUMP)
        }
        val result = progress?.update(fix, now)?.let {
            val away = if (it.status == ProjectionStatus.OFF_ROUTE) it.candidates.firstOrNull()?.crossTrackMetres else null
            FixOutcome(it.status, it.accepted, it.rejection, away)
        } ?: FixOutcome(null)
        append(SessionRecord(journal.nextSequence, RecordKind.FIX, now, id,
            fix = fix, progress = result.accepted, projectionStatus = result.status), durable = false)
        previous = fix
        lastInRun = fix
        gapOpen = false
        return result
    }

    /** Owner reports loss/permission/provider events; repeated gaps coalesce until another fix. */
    @Synchronized fun markGap(reason: GapReason) {
        check(!closed)
        if (state != SessionState.ACTIVE || gapOpen) return
        write(RecordKind.GAP, reason)
        progress?.resetContinuity()
        lastInRun = null
        gapOpen = true
    }
    @Synchronized fun pause() {
        check(!closed && state == SessionState.ACTIVE)
        write(RecordKind.PAUSE, GapReason.PAUSED)
        state = SessionState.PAUSED
        generation++
        progress?.resetContinuity()
        lastInRun = null
    }
    @Synchronized fun resume() {
        check(!closed && state == SessionState.PAUSED)
        write(RecordKind.RESUME)
        state = SessionState.ACTIVE
        generation++
        gapOpen = true
    }
    @Synchronized fun stop() {
        check(!closed)
        if (state == SessionState.STOPPED) return
        write(RecordKind.STOP)
        state = SessionState.STOPPED
        generation++
    }
    @Synchronized fun flush() { check(!closed); journal.flush() }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        generation++
        journal.close()
    }
    private fun write(kind: RecordKind, gap: GapReason? = null) {
        append(SessionRecord(journal.nextSequence, kind, clock.now(), id, gap = gap), durable = true)
    }
    private fun append(record: SessionRecord, durable: Boolean) {
        journal.append(record, durable)
        onAppend(record)
    }

    companion object {
        /** A null [section] records a walk with no route to follow. */
        fun start(directory: File, section: TrackSection?, clock: TrackingClock,
                  batch: JournalBatch = JournalBatch(), fixPolicy: FixPolicy = FixPolicy(),
                  progressPolicy: ProgressPolicy = ProgressPolicy()): RouteSessionRecorder {
            check(directory.isDirectory || directory.mkdirs())
            val id = UUID.randomUUID().toString()
            val file = File(directory, "$id.btrack")
            check(file.createNewFile())
            val journal = try { SessionJournal(file, batch) } catch (e: Throwable) { file.delete(); throw e }
            try {
                val progress = progressPolicy.takeIf { section != null }
                val now = clock.now()
                journal.append(SessionRecord(0, RecordKind.START, now, id, section?.definition, fixPolicy, progress), durable = true)
                return RouteSessionRecorder(id, file, journal, clock, section, now, fixPolicy, progress, SessionState.ACTIVE)
            } catch (e: Throwable) { runCatching { journal.close() }; file.delete(); throw e }
        }

        /** Reopening never resumes sensors automatically. Active recordings recover paused with a gap. */
        fun reopen(file: File, clock: TrackingClock, batch: JournalBatch = JournalBatch(),
                   onRecord: (SessionRecord) -> Unit = {}): RouteSessionRecorder {
            require(file.isFile)
            val journal = SessionJournal(file, batch)
            try {
                var first: SessionRecord? = null
                var latestTime: ClockReading? = null
                var lastFix: PositionFix? = null
                var state = SessionState.ACTIVE
                journal.replay { record ->
                    if (first == null) {
                        check(record.kind == RecordKind.START)
                        first = record
                    }
                    check(record.sessionId == first.sessionId)
                    state = when (record.kind) {
                        RecordKind.PAUSE -> SessionState.PAUSED
                        RecordKind.RESUME -> SessionState.ACTIVE
                        RecordKind.STOP -> SessionState.STOPPED
                        else -> state
                    }
                    record.fix?.let { lastFix = it }
                    latestTime = record.time
                    onRecord(record)
                }
                val header = checkNotNull(first) { "Session has no complete start record" }
                val section = header.section?.let(::TrackSection)
                val recorder = RouteSessionRecorder(header.sessionId, file, journal, clock, section, header.time, checkNotNull(header.fixPolicy),
                    section?.let { checkNotNull(header.progressPolicy) }, state)
                recorder.previous = lastFix
                if (state != SessionState.STOPPED) {
                    val gap = if (latestTime!!.bootId == clock.now().bootId) GapReason.PROCESS_RESTART else GapReason.REBOOT
                    recorder.write(RecordKind.GAP, gap)
                    recorder.write(RecordKind.PAUSE)
                    recorder.state = SessionState.PAUSED
                }
                return recorder
            } catch (e: Throwable) { runCatching { journal.close() }; throw e }
        }
    }
}
