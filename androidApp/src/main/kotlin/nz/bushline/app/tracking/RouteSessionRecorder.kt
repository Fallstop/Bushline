package nz.bushline.app.tracking

import java.io.Closeable
import java.io.File
import java.util.UUID
import nz.bushline.shared.tracking.*

/** Service-owned, serialized writer. No activity, application singleton, or upload dependencies. */
class RouteSessionRecorder private constructor(
    val id: String,
    val file: File,
    private val journal: SessionJournal,
    private val clock: TrackingClock,
    val section: TrackSection,
    private val fixPolicy: FixPolicy,
    progressPolicy: ProgressPolicy,
    initialState: SessionState,
) : Closeable {
    var state: SessionState = initialState
        private set
    private val progress = SectionProgress(section, fixPolicy, progressPolicy)
    private var previous: PositionFix? = null
    private var lastInRun: PositionFix? = null
    private var closed = false
    private var gapOpen = false
    private var generation = 0L

    /** Capture when attaching a source; late callbacks from an earlier run cannot enter a resumed run. */
    @Synchronized fun callbackToken(): Long = generation

    @Synchronized fun accept(fix: PositionFix, token: Long): ProgressResult? {
        if (closed || state != SessionState.ACTIVE || token != generation) return null
        val now = clock.now()
        val rejection = fixPolicy.reject(fix, now, previous)
        if (rejection != null) {
            if (rejection != FixRejection.OUT_OF_ORDER) markGap(GapReason.REJECTED_FIX)
            return ProgressResult(ProjectionStatus.REJECTED_FIX, rejection = rejection)
        }
        lastInRun?.let {
            if (it.time.bootId != fix.time.bootId) markGap(GapReason.REBOOT)
            else if (fix.time.elapsedNanos - it.time.elapsedNanos > fixPolicy.maxAgeNanos) markGap(GapReason.LOST_FIX)
        }
        val result = progress.update(fix, now)
        journal.append(SessionRecord(journal.nextSequence, RecordKind.FIX, now, id,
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
        progress.resetContinuity()
        lastInRun = null
        gapOpen = true
    }
    @Synchronized fun pause() {
        check(!closed && state == SessionState.ACTIVE)
        write(RecordKind.PAUSE, GapReason.PAUSED)
        state = SessionState.PAUSED
        generation++
        progress.resetContinuity()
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
        journal.append(SessionRecord(journal.nextSequence, kind, clock.now(), id, gap = gap), durable = true)
    }

    companion object {
        fun start(directory: File, section: TrackSection, clock: TrackingClock,
                  batch: JournalBatch = JournalBatch(), fixPolicy: FixPolicy = FixPolicy(),
                  progressPolicy: ProgressPolicy = ProgressPolicy()): RouteSessionRecorder {
            check(directory.isDirectory || directory.mkdirs())
            val id = UUID.randomUUID().toString()
            val file = File(directory, "$id.btrack")
            check(file.createNewFile())
            val journal = SessionJournal(file, batch)
            try {
                journal.append(SessionRecord(0, RecordKind.START, clock.now(), id,
                    section.definition, fixPolicy, progressPolicy), durable = true)
                return RouteSessionRecorder(id, file, journal, clock, section, fixPolicy, progressPolicy, SessionState.ACTIVE)
            } catch (e: Throwable) { runCatching { journal.close() }; throw e }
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
                val recorder = RouteSessionRecorder(header.sessionId, file, journal, clock,
                    TrackSection(checkNotNull(header.section)), checkNotNull(header.fixPolicy),
                    checkNotNull(header.progressPolicy), state)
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
