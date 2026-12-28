package nz.bushline.app.watch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WatchTilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val names = byteArrayOf(0, 0, 9, 9, 2, 3, 'P'.code.toByte(), 'i'.code.toByte(), 'k'.code.toByte())
    private val wide = byteArrayOf(2, 0, 5, 6)
    private val pack by lazy {
        val bytes = TestPack.of(mapOf(TileKey(0, 130, 130) to names, TileKey(3, 130, 130) to wide, TileKey(7, 130, 130) to wide))
        GridPack.open(File(tmp.root, "nz-watch-base-20261228-0123456789ab.tpk").apply { writeBytes(bytes) }, TestPack.headBytes(bytes))
    }
    private val held = MutableStateFlow<WatchBase.Held?>(null)
    private val tiles = BaseTiles(held)

    @Test fun theBaseHasTheWideLevelsAndNeverSaysSeaForTheOthers() {
        assertEquals(WatchTile.NotHere, tiles.tile(TileKey(3, 130, 130)))
        held.value = WatchBase.Held(null)
        assertEquals(WatchTile.NotHere, tiles.tile(TileKey(3, 130, 130)))
        held.value = WatchBase.Held(pack)
        for (level in listOf(3, 7)) {
            assertArrayEquals(wide, (tiles.tile(TileKey(level, 130, 130)) as WatchTile.Drawn).bytes)
            assertEquals(WatchTile.Sea, tiles.tile(TileKey(level, 131, 130)))
        }
        // One has names, the next has none, and one is not even of the map.
        for (key in listOf(TileKey(0, 130, 130), TileKey(0, 131, 130), TileKey(1, 130, 130), TileKey(2, 130, 130), TileKey(8, 130, 130), TileKey(255, 0, 0),
            // A shift by 34 or 35 is one by 2 or 3.
            TileKey(34, 131, 130), TileKey(35, 130, 130), TileKey(35, 131, 130))) {
            assertEquals("$key", WatchTile.NotHere, tiles.tile(key))
        }
        pack.close()
        assertEquals(WatchTile.NotHere, tiles.tile(TileKey(3, 130, 130)))
    }

    @Test fun namesAreWhatFollowsThePixels() {
        assertNull(tiles.names(TileKey(0, 130, 130)))
        held.value = WatchBase.Held(pack)
        assertArrayEquals(names.copyOfRange(2, names.size), tiles.names(TileKey(0, 130, 130)))
        assertEquals(0, tiles.names(TileKey(0, 131, 130))!!.size)
        assertEquals(0, tiles.names(TileKey(2, 130, 130))!!.size)
        assertNull(tiles.names(TileKey(3, 130, 130)))
        pack.close()
        assertNull(tiles.names(TileKey(0, 130, 130)))
    }

    @Test fun saysWhatItCanAnswerOnceItHasLooked() = runBlocking {
        assertNull(withTimeoutOrNull(50) { tiles.holding.first() })
        held.value = WatchBase.Held(null)
        assertEquals(Holding(0, 0), tiles.holding.first())
        held.value = WatchBase.Held(pack)
        // zlib.crc32(b"1|nz-watch-base-20261228-0123456789ab.tpk|")
        assertEquals(Holding(EDITION, 0x108), tiles.holding.first())
        assertNotEquals(EDITION, BaseTiles.edition(pack.name, "nz-topo50-20261213-aaaaaaaaaaaa.tpk"))
    }

    private companion object { val EDITION = 0x4327e0e5u.toInt() }
}
