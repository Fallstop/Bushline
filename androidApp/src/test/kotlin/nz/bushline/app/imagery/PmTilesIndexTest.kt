package nz.bushline.app.imagery

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PmTilesIndexTest {
    private val dir = Files.createTempDirectory("pmt").toFile()

    /** Reference values from the pinned Python pmtiles 3.7.0 zxy_to_tileid. */
    @Test fun hilbertIdsMatchTheReferenceImplementation() {
        mapOf(
            Triple(0, 0L, 0L) to 0L, Triple(1, 0L, 0L) to 1L, Triple(1, 0L, 1L) to 2L, Triple(1, 1L, 1L) to 3L, Triple(1, 1L, 0L) to 4L,
            Triple(2, 3L, 1L) to 17L, Triple(12, 4017L, 2559L) to 18083755L,
            Triple(18, 257088L, 163817L) to 74071063104L, Triple(18, 257097L, 163806L) to 74071062636L,
        ).forEach { (t, id) -> assertEquals("$t", id, PmTilesIndex.tileId(t.first, t.second, t.third)) }
        assertThrows(IllegalArgumentException::class.java) { PmTilesIndex.tileId(1, 2, 0) }
    }

    @Test fun readsTilesRunsAndMissingTilesWithEitherDirectoryCompression() {
        val a = byteArrayOf(1, 2, 3)
        val b = byteArrayOf(9, 9)
        val tiles = listOf(Triple(0, 0L, 0L), Triple(1, 0L, 0L), Triple(1, 0L, 1L), Triple(1, 1L, 0L))
        for (gzip in listOf(true, false)) {
            val f = File(dir, "t$gzip.pmtiles").apply { writeBytes(ImageryFixtures.archive(tiles, listOf(a, b, b, a), gzip)) }
            val index = PmTilesIndex.open(f)
            assertEquals(PmTilesIndex.TILE_TYPE_AVIF, index.header.tileType)
            assertEquals(0 to 1, index.header.minZoom to index.header.maxZoom)
            assertArrayEquals(a, index.tile(0, 0, 0))
            assertArrayEquals(b, index.tile(1, 0, 1))
            assertArrayEquals(a, index.tile(1, 1, 0))
            assertNull(index.tile(1, 1, 1))
            assertEquals(4, index.tileCount)
        }
    }

    @Test fun rejectsFilesThatAreNotPmTilesV3() {
        val f = File(dir, "x").apply { writeBytes(ByteArray(200) { 7 }) }
        assertThrows(IllegalArgumentException::class.java) { PmTilesIndex.open(f) }
    }

    /** Runs only where the pack was built or restored locally (it is not committed). */
    @Test fun realPackProbeTileMatchesItsManifest() {
        val m = ImageryManifest.parse(ImageryFixtures.committedManifest.readText())
        val f = File(ImageryFixtures.repoRoot, m.component.localPath).takeIf { it.isFile } ?: return
        val index = PmTilesIndex.open(f)
        assertEquals(m.minZoom to m.maxZoom, index.header.minZoom to index.header.maxZoom)
        assertNull(ImageryBinding.archiveProblem(index.header, m))
        assertEquals(m.probe.sha256, ImageryFixtures.sha(index.tile(m.probe.z, m.probe.x, m.probe.y)!!))
        assertEquals(750L, index.tileCount)
    }
}
