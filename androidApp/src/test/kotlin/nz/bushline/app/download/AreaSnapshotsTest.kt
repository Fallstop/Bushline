package nz.bushline.app.download

import nz.bushline.shared.download.AreaRelease
import nz.bushline.shared.download.HostedManifest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AreaSnapshotsTest {
    @get:Rule val temp = TemporaryFolder()
    private val envelope = """{"data":"${"Kōwhai".repeat(20_000)}"}""".encodeToByteArray()
    private val release = AreaRelease(sha256(envelope), envelope)
    private val releases get() = File(temp.root, "releases").listFiles()!!.filter { it.extension == "gz" }
    private val manifests get() = File(temp.root, "manifests").listFiles()!!.filter { it.extension == "json" }
    private fun area(id: String) = HostedManifest.area(id, "r1", emptyList(), release = release)
    private fun store(disk: DurableFiles = DurableFiles()) = DownloadStore(temp.root,
        DownloadTransport { _, _ -> error("An empty area cannot require a network request") }, safetyReserveBytes = 0, disk = disk)

    @Test fun sharedSnapshotSurvivesRestartAndPendingJobsUntilLastReference() {
        store().use { s ->
            s.installBlocking(area("first"))
            s.installBlocking(area("second"))
            assertThrows(DownloadStopped::class.java) {
                s.installBlocking(area("paused"), check = { throw DownloadStopped(DownloadState.PAUSED) })
            }
            assertEquals(1, releases.size)
            assertTrue(releases.single().length() < envelope.size / 4)
            assertTrue(manifests.all { it.length() < 512 })
        }
        store().use { s ->
            val first = s.installedManifest("first")!!
            assertArrayEquals(envelope, first.areaRelease!!.bytes)
            assertSame(first.areaRelease, s.installedManifest("second")!!.areaRelease)
            assertSame(first.areaRelease, s.jobs().single().manifest.areaRelease)
            s.deletePack("first")
            s.deletePack("second")
            assertEquals(1, releases.size)
            assertEquals(1, manifests.size)
        }
        store().use { s ->
            s.discardJob("paused")
            assertTrue(releases.isEmpty())
            assertTrue(manifests.isEmpty())
            assertThrows(IllegalArgumentException::class.java) {
                s.installBlocking(HostedManifest.area("first", "r1", emptyList(), "changed"))
            }
            s.installBlocking(area("first"))
        }
    }

    @Test fun legacyReceiptOpensBesideNewOneAndIsNeverRewrittenDuringRecovery() {
        val legacy = HostedManifest.area("old", "r1", emptyList(), envelope.decodeToString())
        store().use { s -> s.installBlocking(legacy); s.installBlocking(area("new")) }
        store().use { s ->
            val previous = s.installedManifest("old")!!
            assertEquals(legacy.originalJson, previous.originalJson)
            assertEquals(legacy.sourceManifestJson, s.installedManifest("new")!!.sourceManifestJson)
            s.deletePack("new")
            assertTrue(releases.isEmpty())
            assertEquals(legacy.originalJson, manifests.single().readText())
        }
    }

    @Test fun cannotPublishDifferentBytesUnderTheSameHashOrLoadACompromisedRelease() {
        store().use { s ->
            val bad = AreaRelease(release.hash, ByteArray(envelope.size))
            assertThrows(IllegalArgumentException::class.java) {
                s.installBlocking(HostedManifest.area("wrong", "bad", emptyList(), release = bad))
            }
            s.installBlocking(area("ok"))
        }
        val saved = releases.single().readBytes()
        java.util.zip.GZIPOutputStream(releases.single().outputStream()).use { it.write(ByteArray(envelope.size)) }
        assertThrows(IllegalArgumentException::class.java) { store().close() }
        assertTrue(manifests.isNotEmpty())
        releases.single().writeBytes(saved.copyOf(saved.size - 3))
        assertThrows(IOException::class.java) { store().close() }
        releases.single().writeBytes(saved)
        store().use { assertEquals(listOf("ok"), it.installedIds()) }
    }

    @Test fun crashBeforeReceiptPublicationDoesNotLeaveAnUnreferencedRelease() {
        val disk = object : DurableFiles() {
            override fun move(source: File, target: File) {
                if (target.parentFile!!.name == "manifests") throw IOException("interrupted")
                super.move(source, target)
            }
        }
        store(disk).use { s -> assertThrows(IOException::class.java) { s.installBlocking(area("trip")) } }
        assertEquals(1, releases.size)
        store().use { s -> assertTrue(releases.isEmpty()); assertTrue(s.installedIds().isEmpty()) }
    }
}
