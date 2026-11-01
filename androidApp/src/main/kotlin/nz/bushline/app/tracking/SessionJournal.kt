package nz.bushline.app.tracking

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord

/** Limits unsynced data; latency is scheduler time, not a guarantee during OS suspension. */
data class JournalBatch(val maxRecords: Int = 8, val maxBytes: Int = 64 * 1024, val maxDelayMillis: Long = 5_000) {
    init { require(maxRecords > 0 && maxBytes > 0 && maxDelayMillis > 0) }
}

internal class SessionJournal(
    file: File,
    private val batch: JournalBatch,
    private val syncFile: (RandomAccessFile) -> Unit = { it.fd.sync() },
) : Closeable {
    private val io = RandomAccessFile(file, "rw")
    private val lock: FileLock
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "bushline-session-sync").apply { isDaemon = true }
    }
    private var scheduled: ScheduledFuture<*>? = null
    private var pendingRecords = 0
    private var pendingBytes = 0
    private var closed = false
    private var failure: Throwable? = null
    var nextSequence: Long = 0
        private set
    init {
        try { lock = checkNotNull(io.channel.tryLock()) { "Session already has a writer" } }
        catch (e: Throwable) { io.close(); executor.shutdownNow(); throw e }
    }

    /** Only an incomplete physical tail is truncated; complete CRC/JSON corruption fails closed. */
    @Synchronized fun replay(consume: (SessionRecord) -> Unit): Boolean {
        check(nextSequence == 0L)
        io.seek(0)
        var repaired = false
        while (io.filePointer < io.length()) {
            val start = io.filePointer
            if (io.length() - start < 4) { truncate(start); repaired = true; break }
            val size = io.readInt()
            check(size in 1..MAX_RECORD_BYTES) { "Invalid journal frame size at $start" }
            if (io.length() - io.filePointer < size + 4L) { truncate(start); repaired = true; break }
            val bytes = ByteArray(size)
            io.readFully(bytes)
            check(io.readInt() == crc(bytes)) { "Journal checksum mismatch at $start" }
            val record = SessionCodec.decode(bytes.toString(Charsets.UTF_8))
            check(record.schemaVersion == 1) { "Unsupported session schema" }
            check(record.sequence == nextSequence) { "Journal sequence mismatch" }
            consume(record)
            nextSequence++
        }
        io.seek(io.length())
        return repaired
    }

    @Synchronized fun append(record: SessionRecord, durable: Boolean) {
        checkHealthy()
        check(record.sequence == nextSequence)
        val bytes = SessionCodec.encode(record).toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..MAX_RECORD_BYTES)
        try {
            if (pendingRecords > 0 && pendingBytes + bytes.size + 8 > batch.maxBytes) sync()
            io.writeInt(bytes.size)
            io.write(bytes)
            io.writeInt(crc(bytes))
            nextSequence++
            pendingRecords++
            pendingBytes += bytes.size + 8
            if (durable || pendingRecords >= batch.maxRecords || pendingBytes >= batch.maxBytes) sync()
            else if (scheduled == null) scheduled = executor.schedule({
                synchronized(this) {
                    scheduled = null
                    if (!closed) try { sync() } catch (e: Throwable) { failure = e }
                }
            }, batch.maxDelayMillis, TimeUnit.MILLISECONDS)
        } catch (e: Throwable) { failure = e; throw e }
    }

    @Synchronized fun flush() { checkHealthy(); sync() }
    private fun checkHealthy() { check(!closed); failure?.let { throw IllegalStateException("Journal failed", it) } }
    private fun sync() {
        scheduled?.cancel(false)
        scheduled = null
        if (pendingRecords > 0) syncFile(io)
        pendingRecords = 0
        pendingBytes = 0
    }
    private fun truncate(length: Long) { io.setLength(length); syncFile(io) }
    @Synchronized override fun close() {
        if (closed) return
        try { checkHealthy(); sync() } finally {
            closed = true
            executor.shutdownNow()
            try { lock.release() } finally { io.close() }
        }
    }
    companion object {
        internal const val MAX_RECORD_BYTES = 4 * 1024 * 1024
        internal fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt()
    }
}
