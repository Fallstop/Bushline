package nz.bushline.app.tileapi

import nz.bushline.app.download.*
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tileapi.Blob
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AreaRepairTest {
    private val folder = Files.createTempDirectory("repair").toFile()
    private val bytes = (1..3).map { ByteArray(it * 1024) { i -> (i * 7).toByte() } }
    private val blobs = bytes.map { Blob(sha256(it), it.size.toLong()) }
    private val left = HostedManifest.area("left", "r1", blobs.take(2))
    private val right = HostedManifest.area("right", "r1", blobs.takeLast(2))
    private val requests = mutableListOf<String>()
    private fun store() = DownloadStore(folder, DownloadTransport { path, _ ->
        requests += path
        val ref = (left.components + right.components).first { it.objectRef.url == path }.objectRef
        response(ref, bytes[blobs.indexOfFirst { it.sha256 == ref.sha256 }])
    }, safetyReserveBytes = 0)

    private fun installed() {
        store().use { it.installBlocking(left); it.installBlocking(right) }
        requests.clear()
    }

    @Test fun areasMadeFromVerifiedLocalFilesCommitEvenWithoutANetworkJob() {
        val reuse = HostedManifest.area("copy", "r1", blobs.take(2))
        installed()
        store().use { store ->
            assertThrows(DownloadStopped::class.java) {
                store.installBlocking(reuse, check = { throw DownloadStopped(DownloadState.PAUSED) })
            }
            assertThrows(DownloadStopped::class.java) {
                store.finishLocalArea("copy") { throw DownloadStopped(DownloadState.PAUSED) }
            }
            assertNull(store.acquireMap("copy"))
            store.finishLocalArea("copy") {}
            assertTrue(store.jobs().isEmpty())
            assertTrue(requests.isEmpty())
        }
        store().use { it.acquire("copy")!!.close() }
    }

    @Test fun aMissingFileKeepsTheReceiptAndOnlyVerifiedSurvivorsAreExposed() {
        installed()
        val sha = blobs[1].sha256
        assertTrue(File(folder, "objects/$sha").delete())
        store().use { store ->
            assertEquals(setOf(sha), store.missingObjects())
            assertThrows(IllegalArgumentException::class.java) { store.acquire("left") }
            store.acquireMap("left")!!.use { lease ->
                assertFalse(lease.pack.dataStored)
                assertEquals(listOf(blobs[0].sha256), lease.pack.files.keys.toList())
            }
            assertEquals(0L, store.durableBytes(right)[sha])
            assertThrows(DownloadStopped::class.java) {
                store.installBlocking(left, check = { throw DownloadStopped(DownloadState.PAUSED) })
            }
        }
        assertTrue(requests.isEmpty())
        store().use { store ->
            assertEquals(DownloadState.PAUSED, store.jobs().single().state)
            assertTrue(store.installBlocking(left).dataStored)
            assertEquals(listOf(left.components.first { it.objectRef.sha256 == sha }.objectRef.url), requests)
            assertTrue(store.missingObjects().isEmpty())
            store.acquire("right")!!.use { assertArrayEquals(bytes[1], it.pack.files.getValue(sha).readBytes()) }
        }
    }

    @Test fun deliberateCheckCatchesSameLengthDamageEvenWithPreservedTimestamp() {
        installed()
        val sha = blobs[0].sha256
        val file = File(folder, "objects/$sha")
        val stamp = file.lastModified()
        file.writeBytes(ByteArray(bytes[0].size))
        assertTrue(file.setLastModified(stamp))
        store().use { store ->
            store.verifyArea("left")
            assertEquals(setOf(sha), store.missingObjects())
            assertTrue(requests.isEmpty())
            store.acquire("right")!!.close()
            store.installBlocking(left)
            assertArrayEquals(bytes[0], file.readBytes())
            assertEquals(1, requests.size)
        }
        store().use { assertTrue(it.missingObjects().isEmpty()) }
    }
}
