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

    @Test fun leafDirectoriesAreReadOnDemandAndKeepRunsAndGaps() {
        val root = byteArrayOf(2, 1, 2, 0, 0, 5, 5, 1, 0)
        val first = byteArrayOf(1, 1, 1, 1, 1)
        val second = byteArrayOf(1, 3, 1, 1, 2)
        val header = java.nio.ByteBuffer.allocate(127).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("PMTiles".toByteArray()); put(3)
            putLong(8, 127); putLong(16, root.size.toLong())
            putLong(40, 127L + root.size); putLong(56, 127L + root.size + first.size + second.size)
            put(97, 1); put(98, 1); put(99, 5); put(100, 1); put(101, 1)
        }.array()
        val file = File(dir, "leaves.pmtiles").apply { writeBytes(header + root + first + second + byteArrayOf(42, 43)) }
        val index = PmTilesIndex.open(file)
        assertArrayEquals(byteArrayOf(42), index.tile(1, 0, 0))
        assertNull(index.tile(1, 0, 1))
        assertArrayEquals(byteArrayOf(43), index.tile(1, 1, 1))
        assertEquals(2, index.tileCount)
        val bodies = mutableListOf<Int>()
        index.forEachBody { bodies += it.single().toInt() }
        assertEquals(listOf(42, 43), bodies)
        // An unreadable unrelated leaf must not delay or prevent accessing the first leaf.
        file.writeBytes(header + root + first + ByteArray(5) { 0x80.toByte() } + byteArrayOf(42, 43))
        assertArrayEquals(byteArrayOf(42), PmTilesIndex.open(file).tile(1, 0, 0))
    }

}
