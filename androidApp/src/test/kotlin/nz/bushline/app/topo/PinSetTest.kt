package nz.bushline.app.topo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class PinSetTest {
    @get:Rule val temp = TemporaryFolder()
    private val name = "nz-topo50-20261124-a.tpk"

    @Test fun compactListHandlesSignedCoordinatesGapsContinuationAndASecondEmptyPack() {
        val t = longArrayOf(1,0,0,0,127, 0,128,-300,127,128,
            8,Int.MIN_VALUE.toLong(),Int.MAX_VALUE.toLong(),Long.MAX_VALUE-4096,4096, 2,1,-2,20,12)
        val set = PinSet(327, linkedMapOf(name to t, "two.tpk" to LongArray(0)))
        val file = temp.newFile()
        file.writeBytes(set.bytes())
        val read = PinSet.read(file)
        assertEquals(set.fetch, read.fetch)
        assertEquals(set.packs.keys.toList(), read.packs.keys.toList())
        for ((pack,tiles) in set.packs) assertArrayEquals(tiles, read.packs.getValue(pack))
        assertArrayEquals(set.bytes(),read.bytes())
    }

    @Test fun everyByteOfTheReceiptIsCoveredAndEvenChecksummedCountsAreBounded() {
        val good = PinSet(1, mapOf(name to longArrayOf(1,112,-222,218523455,7438))).bytes()
        val file = temp.newFile()
        fun reject(bytes: ByteArray) {
            file.writeBytes(bytes)
            assertThrows(IllegalArgumentException::class.java) { PinSet.read(file) }
        }
        for (i in good.indices) reject(good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
        fun checked(body: ByteArray) = body + MessageDigest.getInstance("SHA-256").digest(body)
        val data = good.copyOf(good.size-32)
        reject(checked(data + 0))
        reject(checked(data.copyOf(data.size-1)))
        reject(checked("BPN2".toByteArray() + ByteArray(10) { 0xff.toByte() }))
        reject(checked(data.copyOf(7+name.length) + byteArrayOf(-1,-1,-1,127)))
        assertThrows(IllegalArgumentException::class.java) { PinSet(0,mapOf(name to LongArray(0))) }
    }

    @Test fun readOldPlansWithoutRewritingAndReduceTheSpaceForANewOne() {
        val text = buildString {
            append("bushline-topo-pins 1 200\n").append(name).append(" 2048\n")
            repeat(2048) { i -> append("0 ${i % 32} ${i / 32} ${200000000L + 165534L*i} 165534\n") }
        }
        val file = temp.newFile()
        file.writeText(text)
        val old = PinSet.read(file)
        assertEquals(text,file.readText())
        val compact = old.bytes()
        assertTrue(compact.size < text.length / 2)
        file.writeBytes(compact)
        assertArrayEquals(old.packs.getValue(name),PinSet.read(file).packs.getValue(name))
    }
}
