package nz.bushline.app.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The two read-only accessors the app's repository adds: they must not change transfer or install semantics. */
class StoreReadersTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(2 * 1024 * 1024 + 5) { (it % 251).toByte() }

    @Test fun durableBytesCountsOnlyJournalledOffsetsAndInstalledManifestNeedsNoHashing() {
        val manifest = hosted(data)
        val sha = manifest.components.single().objectRef.sha256
        val control = DownloadControl()
        DownloadStore(temp.root, MemoryTransport(data), safetyReserveBytes = 0).use { store ->
            assertEquals(mapOf(sha to 0L), store.durableBytes(manifest))
            assertThrows(DownloadStopped::class.java) {
                store.installBlocking(manifest, control::check) { control.pause() }
            }
            val partial = store.durableBytes(manifest).getValue(sha)
            assertTrue(partial in 1L until data.size)
            assertNull(store.installedManifest("test-pack"))
            store.installBlocking(manifest)
            assertEquals(mapOf(sha to data.size.toLong()), store.durableBytes(manifest))
            assertEquals("r1", store.installedManifest("test-pack")!!.revision)
            assertEquals(manifest.originalJson, store.installedManifest("test-pack")!!.originalJson)
        }
    }
}
