package nz.bushline.app.tracking

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.nio.ByteBuffer
import java.nio.channels.Channels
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
    private val frames = JournalFrames()
    private val frame = ByteBuffer.allocate(512)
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
        val length = io.length()
        // This adapter borrows the locked channel. Closing it would also close the writer.
        val good = frames.read(Channels.newInputStream(io.channel), length) {
            consume(it)
            nextSequence++
        }
        if (good < length) truncate(good)
        io.seek(good)
        return good < length
    }

    @Synchronized fun append(record: SessionRecord, durable: Boolean) {
        checkHealthy()
        check(record.sequence == nextSequence)
        val bytes = frames.encode(record)
        require(bytes.size in 1..MAX_RECORD_BYTES)
        try {
            if (pendingRecords > 0 && pendingBytes + bytes.size + 8 > batch.maxBytes) sync()
            if (bytes.size + 8 <= frame.capacity()) {
                // A single write per position. Keep the large section snapshot out of this buffer.
                frame.clear()
                frame.putInt(bytes.size).put(bytes).putInt(crc(bytes))
                io.write(frame.array(), 0, frame.position())
            } else {
                io.writeInt(bytes.size)
                io.write(bytes)
                io.writeInt(crc(bytes))
            }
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
