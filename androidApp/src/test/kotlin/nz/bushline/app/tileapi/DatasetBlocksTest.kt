package nz.bushline.app.tileapi

import nz.bushline.app.download.sha256
import nz.bushline.shared.tileapi.Blob
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random

class DatasetBlocksTest {
    private val file = File.createTempFile("guide-", ".bsz").apply { deleteOnExit() }
    private val block = DatasetBlocks.BLOCK
    private fun descriptor(source: ByteArray) = Blob(sha256(source), source.size.toLong())

    @Test fun incompressibleAndShortLastBlocksAndArbitraryGuideRanges() {
        val random = Random(103)
        for (n in listOf(1, block - 1, block, block + 1, 4 * block, 5 * block + 11)) {
            val source = random.nextBytes(n)
            val descriptor = descriptor(source)
            DatasetBlocks.write(file, descriptor, source.inputStream())
            assertTrue(DatasetBlocks.verified(file, descriptor))
            assertArrayEquals(source, DatasetBlocks.read(file))
            val cuts = listOf(0, 1, block - 1, block, block + 1, 2 * block, n - 1, n).filter { it in 0..n }
            for (i in cuts) for (j in cuts) if (i <= j) {
                assertArrayEquals(source.copyOfRange(i, j), DatasetBlocks.read(file, i, j))
            }
            assertThrows(IOException::class.java) { DatasetBlocks.read(file, -1, 1) }
            assertThrows(IOException::class.java) { DatasetBlocks.read(file, 0, n + 1) }
        }
    }

    @Test fun verifyBindsContentsRejectsDamageAndShifts() {
        val source = ByteArray(2 * block) { it.toByte() }
        val descriptor = descriptor(source)
        DatasetBlocks.write(file, descriptor, source.inputStream())
        assertTrue(file.length() < source.size / 10)
        val copy = file.readBytes()
        assertFalse(DatasetBlocks.verified(file, descriptor(ByteArray(source.size))))
        for (at in listOf(0, 7, 10, copy.size - 36, copy.lastIndex)) {
            RandomAccessFile(file, "rw").use { it.seek(at.toLong()); it.writeByte(copy[at].toInt() xor 1) }
            assertFalse(DatasetBlocks.verified(file, descriptor))
            file.writeBytes(copy)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DatasetBlocks.write(file, descriptor, ByteArray(source.size).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            DatasetBlocks.write(file, descriptor, (source + 0.toByte()).inputStream())
        }
        assertThrows(IOException::class.java) {
            DatasetBlocks.write(file, descriptor, source.inputStream(0, source.size - 1))
        }
    }
}
