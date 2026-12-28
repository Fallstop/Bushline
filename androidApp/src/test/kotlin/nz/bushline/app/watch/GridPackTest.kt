package nz.bushline.app.watch

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class GridPackTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun open(bytes: ByteArray, headBytes: Int = TestPack.headBytes(bytes)) =
        GridPack.open(File(tmp.root, "nz-test.tpk").apply { writeBytes(bytes) }, headBytes)

    @Test fun findsEachTileInItsBlockItsPageAndItsLayer() {
        val tiles = listOf(
            TileKey(3, 128, 128), TileKey(3, 129, 128), TileKey(3, 128, 131), TileKey(3, 132, 128), TileKey(3, 255, 255),
            TileKey(3, 256, 128), TileKey(3, 383, 511), TileKey(4, 128, 128), TileKey(7, 200, 300),
        ).withIndex().associate { (i, key) -> key to ByteArray(3 + 40 * i) { b -> (i + b).toByte() } }
        open(TestPack.of(tiles)).use { pack ->
            assertEquals("base", pack.what)
            assertEquals("nz-test.tpk", pack.name)
            repeat(2) { for ((key, bytes) in tiles) assertArrayEquals("$key", bytes, pack.tile(4 shl key.level, key.x, key.y)) }
        }
    }

    @Test fun nothingIsNotTheSameAsNoSuchLayer() {
        open(TestPack.of(mapOf(TileKey(3, 128, 128) to byteArrayOf(1)), levels = 3..4)).use { pack ->
            // Of the same block, another block, a page with nothing in it, outside the grid on each side.
            for ((x, y) in listOf(129 to 128, 160 to 128, 256 to 256, 0 to 128, 128 to 0, 384 to 128, 128 to 512, 65535 to 65535)) {
                assertEquals("$x $y", 0, pack.tile(32, x, y)!!.size)
            }
            assertEquals(0, pack.tile(64, 128, 128)!!.size)
            assertNull(pack.tile(4, 128, 128))
            assertNull(pack.tile(128, 128, 128))
        }
    }

    @Test fun moreBlocksThanAPageOfMemoryHolds() {
        val far = (0 until 60).associate { TileKey(3, 128 + it % 2 * 128, 128 + it / 2 % 3 * 128 + it) to ByteArray(700) { b -> (b * it).toByte() } }
        open(TestPack.of(far)).use { pack -> for ((key, bytes) in far) assertArrayEquals(bytes, pack.tile(32, key.x, key.y)) }
    }

    @Test fun whatIsNoPackOrACutOneFails() {
        val whole = TestPack.of(mapOf(TileKey(3, 128, 128) to ByteArray(50) { 7 }))
        assertThrows(IOException::class.java) { open(whole.copyOf().also { it[0] = 'b'.code.toByte() }) }
        assertThrows(IOException::class.java) { open(whole.copyOf().also { it[8] = 2 }) }
        assertThrows(IOException::class.java) { open(whole.copyOf(100), 2000) }
        assertThrows(IOException::class.java) { open(whole.copyOf().also { it[20] = 0 }) }
        open(whole.copyOf(whole.size - 1)).use { pack -> assertThrows(IOException::class.java) { pack.tile(32, 128, 128) } }
        val closed = open(whole).also { it.close() }
        assertThrows(IOException::class.java) { closed.tile(32, 128, 128) }
    }

    /** One the watch's builders made, of heights. */
    @Test fun opensAPackOfTheBuilders() {
        val file = File("../pebble/test/golden/heights.tpk")
        GridPack.open(file, TestPack.headBytes(file.readBytes())).use { assertEquals("heights", it.what) }
    }
}
