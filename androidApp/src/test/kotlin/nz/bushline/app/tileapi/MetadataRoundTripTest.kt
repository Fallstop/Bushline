package nz.bushline.app.tileapi

import nz.bushline.app.download.OriginHttpTransport
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MetadataRoundTripTest {
    @Test fun refreshedGraphMatchesReverifiedSnapshotIncludingOptionalDatasets() {
        FakeRelease(doc = FakeDatasets.all).use { fake ->
            val root = Files.createTempDirectory("metadata-roundtrip").toFile()
            try {
                val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
                val client = MetadataClient(transport, root)
                val live = client.refresh()
                val disk = MetadataClient(transport, root).lastVerified()!!
                assertEquals(live.release, disk.release)
                assertEquals(live.indices, disk.indices)
                assertEquals(live.datasets.map { it.dataset }, disk.datasets.map { it.dataset })
                live.datasets.zip(disk.datasets).forEach { (a, b) -> assertArrayEquals(a.descriptor, b.descriptor) }
                assertArrayEquals(live.snapshot, disk.snapshot)
                assertEquals(1, disk.datasets.size)
                val stored = File(root, "verified.json")
                stored.writeText(stored.readText().replace("Test aerial", "Evil aerial"))
                assertThrows(IllegalArgumentException::class.java) { client.lastVerified() }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun failedOptionalDatasetStaysAbsentFromBothGraphsAndCanRetry() {
        FakeRelease(doc = FakeDatasets.all).use { fake ->
            val root = Files.createTempDirectory("metadata-optional").toFile()
            try {
                val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
                val client = MetadataClient(transport, root)
                fake.corruptPath = FakeDatasets.DESCRIPTOR
                assertTrue(client.refresh().datasets.isEmpty())
                assertTrue(client.lastVerified()!!.datasets.isEmpty())
                fake.corruptPath = null
                assertEquals(1, client.refresh().datasets.size)
                assertEquals(1, client.lastVerified()!!.datasets.size)
            } finally { root.deleteRecursively() }
        }
    }
}
