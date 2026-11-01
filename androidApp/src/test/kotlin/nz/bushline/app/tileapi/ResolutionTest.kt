package nz.bushline.app.tileapi

import nz.bushline.app.download.*
import nz.bushline.app.imagery.ImageryFixtures
import nz.bushline.shared.tileapi.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ResolutionTest {
    @Test fun requestedReleaseThenNewestInstalledAndEmptyTiles() = FakeRelease().use { fake ->
        val root = Files.createTempDirectory("resolution").toFile()
        val metadata = MetadataClient(OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true), File(root, "metadata")).refresh()
        val index = metadata.indices.first()
        val oldBytes = byteArrayOf(10, 11); val newBytes = byteArrayOf(20, 21)
        fun candidate(release: String, published: String, bytes: ByteArray): ArchiveTiles.InstalledLayer {
            val file = File(root, release).apply { writeBytes(ImageryFixtures.archive(listOf(Triple(1, 0L, 0L)), listOf(bytes), false)) }
            val cell = index.cells.first()
            val layer = index.layer.copy(release = release)
            return ArchiveTiles.InstalledLayer(index.copy(layer = layer), published, mapOf(cell.archive.blob.sha256 to file))
        }
        val old = candidate("old", "2026-10-01T00:00:00Z", oldBytes)
        val newest = candidate("new", "2026-11-01T00:00:00Z", newBytes)
        val resolver = ArchiveTiles { listOf(newest, old) }
        assertArrayEquals(oldBytes, resolver.resolve("old", "aerial", Tile(1, 0, 0))!!.bytes)
        assertArrayEquals(newBytes, resolver.resolve("unknown", "aerial", Tile(1, 0, 0))!!.bytes)
        assertNull(resolver.resolve("old", "aerial", Tile(1, 1, 1))!!.bytes)
        // An installed index that is not the requested release must not answer "empty" for the network.
        assertNull(resolver.resolve("unknown", "aerial", Tile(1, 1, 1)))
        assertNull(resolver.resolve("old", "aerial", Tile(0, 0, 0)))
        assertNull(resolver.resolve("old", "missing", Tile(1, 0, 0)))
        val fractional = candidate("fractional", "2026-11-01T00:00:00.1Z", byteArrayOf(30))
        assertArrayEquals(byteArrayOf(30), ArchiveTiles { listOf(newest, fractional) }.resolve("unknown", "aerial", Tile(1, 0, 0))!!.bytes)
    }
}
