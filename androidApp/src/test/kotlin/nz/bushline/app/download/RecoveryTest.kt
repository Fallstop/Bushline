package nz.bushline.app.download

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import nz.bushline.shared.download.HostedManifest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class RecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(2 * 1024 * 1024 + 13) { (it % 251).toByte() }
    private class Crash : Error()

    @Test fun crashBeforeCheckpointCommitDiscardsUnflushedJournalTail() {
        var stateWrites = 0
        val disk = object : DurableFiles() {
            override fun move(source: File, target: File) {
                if (target.name.endsWith(".state") && ++stateWrites == 3) throw Crash()
                super.move(source, target)
            }
        }
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0, disk = disk).use {
            assertThrows(Crash::class.java) { it.installBlocking(hosted(data)) }
        }
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0).use {
            assertEquals(DownloadState.PAUSED, it.jobs().single().state)
            assertEquals(0L, it.usage().partialBytes)
            it.installBlocking(hosted(data))
            it.acquire("test-pack")!!.close()
        }
    }

    @Test fun crashAfterObjectPromotionRetainsObjectAndNeedsNoNetwork() {
        val disk = object : DurableFiles() {
            override fun move(source: File, target: File) {
                super.move(source, target)
                if (source.name.endsWith(".part")) throw Crash()
            }
        }
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0, disk = disk).use {
            assertThrows(Crash::class.java) { it.installBlocking(hosted(data)) }
        }
        DownloadStore(temp.root, { _, _ -> error("already stored") }, safetyReserveBytes = 0).use {
            assertEquals(DownloadState.PAUSED, it.jobs().single().state)
            assertEquals(0L, it.usage().partialBytes)
            it.installBlocking(hosted(data))
            it.acquire("test-pack")!!.close()
        }
    }

    @Test fun corruptCompletePartial416RestartsAndRehashes() {
        val disk = object : DurableFiles() {
            override fun move(source: File, target: File) {
                if (source.name.endsWith(".part")) throw Crash()
                super.move(source, target)
            }
        }
        val hash = sha256(data)
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0, disk = disk).use {
            assertThrows(Crash::class.java) { it.installBlocking(hosted(data)) }
        }
        RandomAccessFile(File(temp.root, "staging/$hash.part"), "rw").use { it.write(89); it.fd.sync() }
        val transport = MemoryTransport(data)
        DownloadStore(temp.root, transport, safetyReserveBytes = 0).use {
            it.installBlocking(hosted(data))
            it.acquire("test-pack")!!.use { lease -> assertArrayEquals(data, lease.pack.files.getValue("vector").readBytes()) }
        }
        assertEquals(2, transport.requests.size)
        assertEquals("bytes=${data.size}-", transport.requests[0]["Range"])
        assertNull(transport.requests[1]["Range"])
    }

    @Test fun coroutineCancellationPersistsPause() {
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0).use { store ->
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                runBlocking {
                    val job = coroutineContext[Job]!!
                    store.install(hosted(data)) { job.cancel() }
                }
            }
            assertEquals(DownloadState.PAUSED, store.jobs().single().state)
            assertTrue(store.installedIds().isEmpty())
        }
    }

    @Test fun secondComponentFailureNeverReplacesOldRevisionAndResumesDedupe() {
        val first = byteArrayOf(1, 2, 3)
        val second = byteArrayOf(4, 5, 6)
        val newManifest = combined(first, second)
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0).use { it.installBlocking(hosted(data)) }
        DownloadStore(temp.root, { path, _ ->
            if (path.contains(sha256(first))) response(newManifest.components[0].objectRef, first)
            else throw IOException("second object unavailable")
        }, safetyReserveBytes = 0).use {
            assertThrows(IOException::class.java) { it.installBlocking(newManifest) }
            it.acquire("test-pack")!!.use { lease -> assertEquals("r1", lease.pack.manifest.revision) }
            assertEquals(data.size + first.size.toLong(), it.usage().uniqueObjectBytes)
        }
        var calls = 0
        DownloadStore(temp.root, { path, _ ->
            calls++
            assertTrue(path.contains(sha256(second)))
            response(newManifest.components[1].objectRef, second)
        }, safetyReserveBytes = 0).use {
            it.installBlocking(newManifest)
            assertEquals(1, calls)
            it.acquire("test-pack")!!.use { lease -> assertEquals("r2", lease.pack.manifest.revision) }
            it.collectGarbage()
            assertEquals(6L, it.usage().uniqueObjectBytes)
        }
    }

    private fun combined(first: ByteArray, second: ByteArray): HostedManifest {
        val a = Json.parseToJsonElement(hosted(first, revision = "r2").originalJson).jsonObject
        val b = Json.parseToJsonElement(hosted(second, revision = "r2").originalJson).jsonObject
        fun components(root: JsonObject, nested: Boolean): JsonObject {
            val owner = if (nested) root.getValue("fixture").jsonObject else root
            return owner.getValue("components").jsonArray.single().jsonObject
        }
        fun pair(nested: Boolean) = JsonArray(listOf(components(a, nested),
            JsonObject(components(b, nested) + ("id" to JsonPrimitive("topo")))))
        val fixture = JsonObject(a.getValue("fixture").jsonObject + ("components" to pair(true)))
        return HostedManifest.parse(JsonObject(a + mapOf("fixture" to fixture, "components" to pair(false))).toString().toByteArray())
    }
}
