package nz.bushline.app.tracking

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Test

class JournalBatchTest {
    private fun file() = Files.createTempFile("bushline-journal", ".btrack").toFile().apply { deleteOnExit() }
    private fun record(sequence: Long) = SessionRecord(sequence, RecordKind.GAP,
        ClockReading("boot", 1, 1700000000000), "session", gap = GapReason.LOST_FIX)

    @Test fun countAndExplicitFlushBoundUnsyncedWrites() {
        val syncs = AtomicInteger()
        SessionJournal(file(), JournalBatch(maxRecords = 2, maxDelayMillis = 60_000), { syncs.incrementAndGet() }).use {
            it.append(record(0), durable = false)
            assertEquals(0, syncs.get())
            it.append(record(1), durable = false)
            assertEquals(1, syncs.get())
            it.append(record(2), durable = false)
            it.flush()
            assertEquals(2, syncs.get())
            it.append(record(3), durable = true)
            assertEquals(3, syncs.get())
        }
    }
    @Test fun bytesAndDeadlineAlsoTriggerSync() {
        val syncs = AtomicInteger()
        SessionJournal(file(), JournalBatch(maxBytes = 1), { syncs.incrementAndGet() }).use {
            it.append(record(0), durable = false)
            assertEquals(1, syncs.get())
        }
        val done = CountDownLatch(1)
        SessionJournal(file(), JournalBatch(maxDelayMillis = 20), { done.countDown() }).use {
            it.append(record(0), durable = false)
            assertTrue("Pending batch was not synced", done.await(2, TimeUnit.SECONDS))
        }
    }
    @Test fun syncFailureStopsFurtherAppends() {
        val journal = SessionJournal(file(), JournalBatch(maxRecords = 1), { throw java.io.IOException("disk failed") })
        try { journal.append(record(0), durable = false); fail("Sync should fail") }
        catch (_: java.io.IOException) { }
        try { journal.append(record(1), durable = false); fail("Failed writer must be poisoned") }
        catch (_: IllegalStateException) { }
        try { journal.close() } catch (_: IllegalStateException) { }
    }
}
