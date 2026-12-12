package nz.bushline.app.offline

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import nz.bushline.shared.tileapi.*
import org.junit.Assert.*
import org.junit.Test

class TileInfoPageTest {
    private val archive = Blob("a".repeat(64), 16384)
    private val page = 1_234_567_890L
    private val first = page shl 6
    private fun raw(mask: Long): ByteArray {
        val data = ByteBuffer.allocate(TileInfoPage.HEADER + mask.countOneBits()*44).order(ByteOrder.LITTLE_ENDIAN)
        data.put("BTI1".toByteArray()).put(archive.sha256.toByteArray()).putLong(page).putLong(mask)
        for (bit in 0..63) if ((mask and (1L shl bit)) != 0L) {
            data.putLong(127L + bit*128).putInt(bit+1).put(ByteArray(32) { bit.toByte() })
        }
        return data.array()
    }

    @Test fun sparseMasksIncludeTheSignBitAndAllowACompletelyEmptyPage() {
        for (mask in listOf(0L, 1L, 3L or Long.MIN_VALUE, -1L)) {
            val parsed = TileInfoPage(archive, page, raw(mask))
            for (bit in 0..63) {
                val row = parsed.find(first + bit)
                if ((mask and (1L shl bit)) == 0L) assertNull(row)
                else {
                    assertEquals(Blob(bit.toString(16).padStart(2, '0').repeat(32), bit+1L), row!!.first)
                    assertEquals(TileSlice(archive,127L + bit*128),row.second)
                }
            }
            assertThrows(IllegalArgumentException::class.java) { parsed.find(first-1) }
            assertThrows(IllegalArgumentException::class.java) { parsed.find(first+64) }
        }
    }

    @Test fun rejectWrongIdentityDamagedTablesAndOutOfBoundsRanges() {
        val one = raw(1L)
        fun bad(data: ByteArray) {
            assertThrows(IllegalArgumentException::class.java) { TileInfoPage(archive,page,data) }
        }
        for (offset in listOf(0,4,68)) bad(one.copyOf().also { it[offset]++ })
        bad(one.copyOf().also { it[76] = 3 }) // two occupied IDs, one row
        bad(one.copyOf(12))
        bad(one.copyOf(one.size-1))
        bad(one + 0)
        bad(raw(-1L) + 0)
        for (offset in listOf(-1L,0L,126L,archive.bytes,Long.MAX_VALUE)) {
            bad(ByteBuffer.wrap(one.copyOf()).order(ByteOrder.LITTLE_ENDIAN).putLong(84,offset).array())
        }
        for (size in listOf(-1,0,16384,Int.MAX_VALUE)) {
            bad(ByteBuffer.wrap(one.copyOf()).order(ByteOrder.LITTLE_ENDIAN).putInt(92,size).array())
        }
    }

    @Test fun offlineSelectionCanSpanTwoReceiptsWithoutTheOriginalIndexPages() = runBlocking {
        val layer = Layer("nz", "aerial", "Imagery", emptyList(), 1, 18, Bounds(-180.0,-85.0,180.0,85.0),
            "", "raster", "avif", "none", 512, 1, null, JsonRef("index",archive), 1, emptySet(), JsonObject(emptyMap()))
        val index = CellIndex(layer, listOf(Cell(1,1, Archive(archive,1,18), emptyList())))
        val tiles = List(240) { Tile(14,9000+it%24,9000+it/24) }
        val hashes = setOf(archive.sha256)
        val kept = tiles.chunked(120).map { group ->
            val parts = group.associateWith { t ->
                if (t.x % 21 == 0) null else Blob(t.x.toString(16).padStart(64,'0'),20L)
            }
            TileReceipt(TileLayer.AERIAL,"nz",hashes,parts,parts.filterValues { it != null }.keys.associateWith {
                TileSlice(archive,127L + (it.x-9000)*20)
            })
        }
        val probe = TileProbe("http://127.0.0.1:1") { error("No network check expected") }
        probe.retained = kept
        val window = TileWindow(TileLayer.AERIAL,"nz",hashes,tiles.subList(10,210).toSet())
        val quoted = probe.measure(window,index)!!
        assertEquals(window.tiles,quoted.parts.keys)
        assertTrue(quoted.matches(index))
        assertTrue(quoted.parts.values.any { it == null })
        assertEquals(window.tiles.size - quoted.parts.values.count { it == null },quoted.slices.size)
        val small = window.copy(tiles = tiles.subList(112,129).toSet())
        assertEquals(quoted.parts.filterKeys { it in small.tiles },probe.measure(small,index)!!.parts)
        probe.retained = kept.take(1)
        val offline = TileProbe(null).also { it.retained = probe.retained }
        assertNull(offline.measure(window,index))
        assertNull(offline.measure(small,index))
    }
}
