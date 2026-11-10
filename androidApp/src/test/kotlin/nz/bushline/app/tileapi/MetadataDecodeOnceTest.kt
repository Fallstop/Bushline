package nz.bushline.app.tileapi

import nz.bushline.app.download.OriginHttpTransport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files

class MetadataDecodeOnceTest {
    @Test fun theSameSnapshotIsDecodedOnceAndAChangedOneIsVerifiedAgain() {
        FakeRelease().use { fake ->
            val root = Files.createTempDirectory("metadata-once").toFile()
            try {
                val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
                val snapshot = MetadataClient(transport, root).refresh().snapshot
                val client = MetadataClient(transport, root)
                val first = client.lastVerified()!!
                // An offline area carries its own copy of the same bytes.
                assertSame(first, client.decode(snapshot.copyOf()))
                assertArrayEquals(snapshot, first.snapshot)
                val tampered = String(snapshot).replace("Test aerial", "Evil aerial").toByteArray()
                assertThrows(IllegalArgumentException::class.java) { client.decode(tampered) }
                assertThrows(IllegalArgumentException::class.java) { client.decode(tampered) }
                assertNotSame(first, MetadataClient(transport, root).decode(snapshot))
            } finally { root.deleteRecursively() }
        }
    }
}
