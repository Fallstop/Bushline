package nz.bushline.app.download

import nz.bushline.shared.tileapi.TileWindow
import nz.bushline.shared.download.ObjectRef
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TileTransferTest {
    @get:Rule val temp = TemporaryFolder()

    private fun data(i: Int, bytes: Int = 8192) = ByteArray(bytes) { (it + i * 3).toByte() }
    private fun refs(n: Int = 11, bytes: Int = 8192) = List(n) { i ->
        ObjectRef("/v1/r/r1/t/elevation/10/904/$i", sha256(data(i, bytes)), bytes.toLong())
    }
    private val objects get() = File(temp.root, "objects").apply { mkdir() }
    private val staging get() = File(temp.root, "staging").apply { mkdir() }

    @Test fun boundedRequestsCommitInOrderWithOneDurableWriteEach() {
        val refs = refs()
        val owner = Thread.currentThread()
        val full = CountDownLatch(4)
        val writes = mutableListOf<String>()
        val disk = object : DurableFiles() {
            override fun syncDirectory(dir: File) {
                assertSame(owner, Thread.currentThread())
                writes.add(dir.name)
                super.syncDirectory(dir)
            }
        }
        val calls = AtomicInteger()
        val installed = AtomicInteger()
        val fetch = ObjectTransfer(staging, objects, DownloadTransport { path, _ ->
            val i = path.substringAfterLast('/').toInt()
            assertTrue(calls.incrementAndGet() - installed.get() <= 4)
            full.countDown()
            assertTrue(full.await(3, TimeUnit.SECONDS))
            response(refs[i], data(i))
        }, disk) { assertSame(owner, Thread.currentThread()) }
        fetch.fetchAll(refs, { assertSame(owner, Thread.currentThread()) }) { p ->
            assertSame(owner, Thread.currentThread())
            assertEquals(refs[installed.getAndIncrement()].sha256, p.sha256)
            assertEquals(p.totalBytes, p.durableBytes)
        }
        assertEquals(refs.size, installed.get())
        assertEquals(List(refs.size) { "objects" }, writes)
        assertTrue(staging.list()!!.isEmpty())
        refs.forEach { assertEquals(it.sha256, sha256(File(objects, it.sha256))) }
    }

    @Test fun aPauseKeepsOnlyCommittedTilesAndRetryFetchesOnlyMissingOnes() {
        val refs = refs()
        val calls = ConcurrentLinkedQueue<String>()
        val fetch = ObjectTransfer(staging, objects, DownloadTransport { path, _ ->
            val i = path.substringAfterLast('/').toInt()
            calls.add(path)
            response(refs[i], data(i))
        }, DurableFiles()) {}
        val control = DownloadControl()
        assertThrows(DownloadStopped::class.java) {
            fetch.fetchAll(refs, control::check) { control.pause() }
        }
        assertEquals(listOf(refs.first().sha256), objects.list()!!.toList())
        assertTrue(staging.list()!!.isEmpty())
        calls.clear()
        fetch.fetchAll(refs, {}, {})
        assertEquals(refs.drop(1).map { it.url }.sorted(), calls.sorted())
    }

    @Test fun aLargeTileCannotQueueAnotherAndPartialResponsesNeverBecomeFiles() {
        val refs = refs(3, 540000)
        val active = AtomicInteger()
        val fetch = ObjectTransfer(staging, objects, DownloadTransport { path, _ ->
            val i = path.substringAfterLast('/').toInt()
            assertEquals(1, active.incrementAndGet())
            response(refs[i], data(i,540000))
        }, DurableFiles()) {}
        fetch.fetchAll(refs, {}) { active.decrementAndGet() }
        assertThrows(IllegalArgumentException::class.java) { refs[0].copy(bytes = TileWindow.MAX_BYTES + 1) }
        val ref = refs(1).single()
        for (bad in listOf(
            response(ref, data(0), start = 100),
            response(ref, data(0), headers = mapOf("Content-Encoding" to "gzip")),
            response(ref, data(0), headers = mapOf("ETag" to "weak")),
            response(ref, data(1)),
            response(ref, data(0,8191)),
            response(ref, data(0,8193)),
        )) {
            val transfer = ObjectTransfer(staging, objects, DownloadTransport { _, _ -> bad }, DurableFiles()) {}
            val failure = runCatching { transfer.fetchAll(listOf(ref), {}, {}) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException || failure is IOException)
            assertFalse(File(objects, ref.sha256).exists())
        }
    }
}
