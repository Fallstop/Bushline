package nz.bushline.app.tileapi

import nz.bushline.app.download.*
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tileapi.Blob
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class AreaTransferTest {
    @Test fun areaReceiptRetainsRangeResumeAndCorruptionGuarantees() {
        val data = ByteArray(2_300_000) { (it % 251).toByte() }
        val transport = MemoryTransport(data)
        val root = Files.createTempDirectory("area-transfer").toFile()
        val manifest = HostedManifest.area("test-area", "r1", listOf(Blob(sha256(data), data.size.toLong())))
        val control = DownloadControl()
        var store = DownloadStore(root, transport, safetyReserveBytes = 0)
        assertThrows(DownloadStopped::class.java) {
            store.installBlocking(manifest, control::check) { if (it.durableBytes >= 1_048_576) control.pause() }
        }
        assertNull(store.installedManifest("test-area"))
        val durable = store.durableBytes(manifest).values.single()
        assertTrue(durable > 0 && durable < data.size)
        store.close()
        store = DownloadStore(root, transport, safetyReserveBytes = 0)
        assertEquals(DownloadState.PAUSED, store.jobs().single().state)
        store.installBlocking(manifest)
        assertTrue(transport.requests.any { it["Range"] == "bytes=$durable-" && it["If-Range"] == manifest.components.single().objectRef.etag })
        val lease = store.acquire("test-area")!!
        assertArrayEquals(data, lease.pack.files.values.single().readBytes()); lease.close()
        store.deletePack("test-area"); store.close()
        val corrupt = DownloadTransport { _, _ -> response(manifest.components.single().objectRef, data.copyOf().also { it[it.lastIndex] = 0 }) }
        DownloadStore(root, corrupt, safetyReserveBytes = 0).use { s ->
            assertThrows(IllegalStateException::class.java) { s.installBlocking(manifest) }
            assertNull(s.installedManifest("test-area"))
            assertEquals(0, s.usage().partialBytes)
        }
    }
}
