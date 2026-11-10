package nz.bushline.app.download

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DownloadStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(120_001) { (it % 251).toByte() }
    private fun store(http: DownloadTransport = MemoryTransport(data), disk: DurableFiles = DurableFiles()) =
        DownloadStore(temp.root, http, safetyReserveBytes = 0, disk = disk)

    @Test fun deduplicatesAcrossPacksAndLeasesPreventUnlink() {
        val transport = MemoryTransport(data)
        store(transport).use { store ->
            store.installBlocking(hosted(data, "one"))
            store.installBlocking(hosted(data, "two"))
            assertEquals(1, transport.requests.size)
            assertEquals(data.size.toLong(), store.usage().uniqueObjectBytes)
            assertEquals(2L * data.size, store.usage().logicalInstalledBytes)
            val lease = store.acquire("one")!!
            val file = lease.pack.files.getValue("vector")
            store.deletePack("one")
            assertTrue(file.exists())
            store.deletePack("two")
            assertTrue(file.exists())
            assertThrows(IllegalStateException::class.java) { store.close() }
            lease.close()
            store.collectGarbage()
            assertFalse(file.exists())
        }
    }

    @Test fun failedUpdateRetainsOldPackAcrossRestart() {
        store().use { it.installBlocking(hosted(data)) }
        val replacement = byteArrayOf(4, 5, 6)
        store(DownloadTransport { _, _ -> throw IOException("offline") }).use { store ->
            assertThrows(IOException::class.java) { store.installBlocking(hosted(replacement, revision = "r2")) }
            store.acquire("test-pack")!!.use { assertEquals("r1", it.pack.manifest.revision) }
            assertEquals(data.size.toLong(), store.usage().retainedOldBytes)
        }
        store().use { store ->
            assertEquals(DownloadState.FAILED, store.jobs().single().state)
            store.acquire("test-pack")!!.use { assertArrayEquals(data, it.pack.files.getValue("vector").readBytes()) }
            store.discardJob("test-pack")
            assertEquals(listOf("test-pack"), store.installedIds())
        }
    }

    @Test fun anObjectIsHashedOncePerProcessUnlessItChanges() {
        store().use { it.installBlocking(hosted(data)) }
        store().use { store ->
            val file = store.acquire("test-pack")!!.use { it.pack.files.getValue("vector") }
            // Same length, different bytes, a new mtime: the next lease must hash it again and refuse it.
            val bad = data.copyOf().also { it[0] = (it[0] + 1).toByte() }
            file.writeBytes(bad)
            file.setLastModified(file.lastModified() + 2_000)
            assertThrows(IllegalArgumentException::class.java) { store.acquire("test-pack") }
            file.writeBytes(data)
            store.acquire("test-pack")!!.close()
        }
    }

    @Test fun aVerifiedObjectIsNotHashedAgainAtTheNextStartWhileItsLengthAndTimeHold() {
        store().use { it.installBlocking(hosted(data)) }
        val file = store().use { store -> store.acquire("test-pack")!!.use { it.pack.files.getValue("vector") } }
        val time = file.lastModified()
        // Only a hash would notice this: the store opening without complaint shows none was taken.
        file.writeBytes(data.copyOf().also { it[0] = (it[0] + 1).toByte() })
        file.setLastModified(time)
        store().use { it.acquire("test-pack")!!.close() }
        // A lost record costs a round of hashing, which then refuses the damaged object.
        File(temp.root, "verified").delete()
        assertThrows(IllegalArgumentException::class.java) { store() }
    }

    @Test fun immutableRevisionCannotBeReplaced() {
        store().use { store ->
            store.installBlocking(hosted(data))
            assertThrows(IllegalArgumentException::class.java) { store.installBlocking(hosted(byteArrayOf(1))) }
            store.acquire("test-pack")!!.close()
        }
    }

    @Test fun pauseAndCancelPersistAcrossStoreInstances() {
        val large = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        for (cancel in listOf(false, true)) {
            val control = DownloadControl()
            store(MemoryTransport(large)).use { store ->
                assertThrows(DownloadStopped::class.java) {
                    runBlocking {
                        store.install(hosted(large), control) { if (cancel) control.cancel() else control.pause() }
                    }
                }
                assertTrue(store.installedIds().isEmpty())
            }
            store(MemoryTransport(large)).use { store ->
                assertEquals(if (cancel) DownloadState.CANCELLED else DownloadState.PAUSED, store.jobs().single().state)
                store.discardJob("test-pack")
            }
        }
    }

    @Test fun insufficientSpaceMakesNoRequestAndKeepsOldRevision() {
        store().use { it.installBlocking(hosted(data)) }
        var calls = 0
        DownloadStore(temp.root, { _, _ -> calls++; error("must not fetch") },
            safetyReserveBytes = 100, usableSpace = { 110 }).use { store ->
            assertThrows(IllegalArgumentException::class.java) { store.installBlocking(hosted(ByteArray(1000), revision = "r2")) }
            assertEquals(0, calls)
            store.acquire("test-pack")!!.use { assertEquals("r1", it.pack.manifest.revision) }
        }
    }

    @Test fun singleOwnerAcrossInstances() {
        store().use {
            assertThrows(java.nio.channels.OverlappingFileLockException::class.java) { store() }
        }
        store().close()
    }

    @Test fun recoveryCleansOrphansButKeepsReferencedObjectsAndSafeIdentities() {
        store().use { it.installBlocking(hosted(data, id = "pack.tmp", revision = "r.tmp")) }
        File(temp.root, "objects/${"f".repeat(64)}").writeBytes(byteArrayOf(7))
        File(temp.root, "staging/${"e".repeat(64)}.part").writeBytes(byteArrayOf(7))
        File(temp.root, "active/abandoned~tmp").writeText("torn")
        store().use {
            assertEquals(listOf("pack.tmp"), it.installedIds())
            it.acquire("pack.tmp")!!.close()
            assertEquals(data.size.toLong(), it.usage().uniqueObjectBytes)
            assertEquals(0L, it.usage().partialBytes)
        }
    }

    @Test fun crashesBeforeAndAfterPointerCommitRecoverValidRevision() {
        for (after in listOf(false, true)) {
            val root = temp.newFolder()
            val disk = object : DurableFiles() {
                override fun move(source: File, target: File) {
                    if (target.parentFile!!.name == "active") {
                        if (after) super.move(source, target)
                        throw IOException("simulated commit crash")
                    }
                    super.move(source, target)
                }
            }
            DownloadStore(root, MemoryTransport(data), safetyReserveBytes = 0, disk = disk).use {
                assertThrows(IOException::class.java) { it.installBlocking(hosted(data)) }
            }
            DownloadStore(root, MemoryTransport(data), safetyReserveBytes = 0).use {
                assertEquals(if (after) listOf("test-pack") else emptyList<String>(), it.installedIds())
                it.installBlocking(hosted(data))
                it.acquire("test-pack")!!.use { lease -> assertArrayEquals(data, lease.pack.files.getValue("vector").readBytes()) }
            }
        }
    }
}
