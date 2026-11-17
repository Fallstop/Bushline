package nz.bushline.app.offline

import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.DownloadStopped
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.TopoPins
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** A fake pack file: its bytes, served by range, and its tiles as TopoNative.tilesIn lists them. */
internal class FakePack(name: String, slot: Int = 0, size: Int = 4000, built: String = "2026-11-01") {
    val bytes = ByteArray(size) { (it * 31 + name.length).toByte() }
    val pack = TopoPacks.Pack(slot, TopoPacks.Pointer("/topo/$name", size.toLong(), built, null), "TOPOPACK-$name".toByteArray())
    val name get() = pack.pointer.name
    val requests = mutableListOf<LongRange>()

    /** Tiles at (level 1, column i, row 0), each [length] bytes from [offset] onwards. */
    fun tiles(vararg spans: Pair<Int, Int>) = LongArray(spans.size * 5).also { t ->
        spans.forEachIndexed { i, (offset, length) -> longArrayOf(1, i.toLong(), 0, offset.toLong(), length.toLong()).copyInto(t, i * 5) }
    }

    fun get(url: String, range: LongRange): ByteArray {
        assertEquals(pack.pointer.url, url)
        requests += range
        return bytes.copyOfRange(range.first.toInt(), range.last.toInt() + 1)
    }
}

class TopoPinsTest {
    private val dir = Files.createTempDirectory("topo-pins").toFile()
    private fun pins() = TopoPins(dir, reserveBytes = 0)
    private fun TopoPins.fetch(id: String, p: FakePack) = fetch(id, p::get, {}) {}
    private fun blocks(p: FakePack) = File(dir, "packs/${p.name}/b").walkTopDown().filter { it.isFile }.map { it.name }.toSet()

    @Test fun keepsAnAreasBlocksWithAdjacentTilesInOneRequest() {
        val p = FakePack("nz-topo50-a.tpk")
        // Tiles 0 and 1 sit end to end; tile 2 is further on.
        val tiles = p.tiles(100 to 50, 150 to 30, 400 to 20)
        val pins = pins()
        pins.plan("a1", listOf(TopoPins.Need(p.pack, tiles)))
        assertEquals(100L, pins.status().areas.getValue("a1").pending!!.fetch)
        pins.fetch("a1", p)

        assertEquals(listOf(100L..179L, 400L..419L), p.requests)
        assertArrayEquals(p.bytes.copyOfRange(150, 180), pins.block(p.name, 1, 1, 0, 30))
        assertNull("a block is only served at its own length", pins.block(p.name, 1, 1, 0, 31))
        val a = pins.status().areas.getValue("a1")
        assertNull(a.pending)
        assertEquals(listOf(p.name), a.installed!!.packs)
        assertEquals(100L, a.installed!!.bytes)
        assertEquals(100L, a.ownBytes)
        assertEquals(listOf(TopoPins.Kept(p.name, 0, "2026-11-01")), pins.keptPacks())
        assertEquals(p.pack.head.toList(), pins.pack(p.name)!!.head.toList())
    }

    @Test fun areasShareBlocksAndABlockGoesWithTheLastAreaListingIt() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        pins.plan("a1", listOf(TopoPins.Need(p.pack, p.tiles(0 to 10, 10 to 10))))
        pins.fetch("a1", p)
        // The second area shares tile (1, 1, 0) at 10..19 and adds one.
        val second = LongArray(10).also { longArrayOf(1, 1, 0, 10, 10, 1, 2, 0, 20, 10).copyInto(it) }
        pins.plan("a2", listOf(TopoPins.Need(p.pack, second)))
        assertEquals("shared block is not fetched again", 10L, pins.status().areas.getValue("a2").pending!!.fetch)
        p.requests.clear()
        pins.fetch("a2", p)
        assertEquals(listOf(20L..29L), p.requests)

        val s = pins.status()
        assertEquals(10L, s.areas.getValue("a1").ownBytes)
        assertEquals(10L, s.areas.getValue("a2").ownBytes)
        assertEquals(30L, s.keptBytes)
        assertEquals(30L, s.diskBytes - File(dir, "packs/${p.name}").listFiles()!!.filter { it.isFile }.sumOf { it.length() })

        pins.remove("a1")
        assertEquals(setOf("1_0", "2_0"), blocks(p))
        assertNotNull(pins.block(p.name, 1, 1, 0, 10))
        pins.remove("a2")
        assertFalse("a pack no area lists goes, header and all", File(dir, "packs/${p.name}").exists())
        assertTrue(pins.ids().isEmpty())
    }

    @Test fun aStoppedDownloadResumesWithoutFetchingKeptBlocksAgain() {
        val p = FakePack("nz-topo50-a.tpk")
        val tiles = p.tiles(0 to 10, 100 to 10, 200 to 10)
        pins().plan("a1", listOf(TopoPins.Need(p.pack, tiles)))
        var batches = 0
        assertThrows(DownloadStopped::class.java) {
            pins().fetch("a1", p::get, { if (batches++ == 1) throw DownloadStopped(DownloadState.PAUSED) }) {}
        }
        // A new store on the same files, as after process death.
        val again = pins()
        val pending = again.status().areas.getValue("a1").pending!!
        assertEquals(30L, pending.fetch); assertEquals(10L, pending.done)
        assertNull("nothing is the area's until it all is", again.status().areas.getValue("a1").installed)
        p.requests.clear()
        var kept = 0L
        again.fetch("a1", p::get, {}) { kept += it }
        assertEquals(listOf(100L..109L, 200L..209L), p.requests)
        assertEquals(20L, kept)
        assertEquals(30L, again.status().areas.getValue("a1").installed!!.bytes)
    }

    @Test fun aShortResponseKeepsNothingAndFinishesNothing() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        pins.plan("a1", listOf(TopoPins.Need(p.pack, p.tiles(0 to 10))))
        assertThrows(IOException::class.java) { pins.fetch("a1", { _, _ -> ByteArray(9) }, {}) {} }
        assertTrue(blocks(p).isEmpty())
        assertNotNull(pins.status().areas.getValue("a1").pending)
    }

    @Test fun aNewerPackReplacesTheOldOnlyWhenItsDownloadFinishes() {
        val old = FakePack("nz-topo50-old.tpk", built = "2026-10-01")
        val new = FakePack("nz-topo50-new.tpk", built = "2026-11-01")
        val pins = pins()
        pins.plan("a1", listOf(TopoPins.Need(old.pack, old.tiles(0 to 10))))
        pins.fetch("a1", old)
        pins.plan("a1", listOf(TopoPins.Need(new.pack, new.tiles(0 to 12))))
        assertEquals("the old pack still draws while the update waits", listOf(old.name), pins.keptPacks().map { it.name })
        assertNotNull(pins.block(old.name, 1, 0, 0, 10))
        assertEquals(12L, pins.status().areas.getValue("a1").pending!!.fetch)

        pins.discardPending("a1")
        assertNull(pins.status().areas.getValue("a1").pending)
        assertFalse(File(dir, "packs/${new.name}").exists())

        pins.plan("a1", listOf(TopoPins.Need(new.pack, new.tiles(0 to 12))))
        pins.fetch("a1", new)
        assertEquals(listOf(new.name), pins.keptPacks().map { it.name })
        assertFalse(File(dir, "packs/${old.name}").exists())
        assertArrayEquals(new.bytes.copyOfRange(0, 12), pins.block(new.name, 1, 0, 0, 12))
    }

    @Test fun planningRefusesADownloadThatWouldFillThePhone() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = TopoPins(dir, reserveBytes = Long.MAX_VALUE / 2)
        val e = assertThrows(IOException::class.java) { pins.plan("a1", listOf(TopoPins.Need(p.pack, p.tiles(0 to 10)))) }
        assertEquals("Insufficient storage", e.message)
        assertTrue(pins.ids().isEmpty())
    }

    @Test fun adjacentTilesBatchUpToTheRangeLimit() {
        val mib = 1 shl 20
        // Five 1 MiB tiles end to end, a gap, then one 6 MiB tile.
        val t = FakePack("x.tpk").tiles(0 to mib, mib to mib, 2 * mib to mib, 3 * mib to mib, 4 * mib to mib, 6 * mib to 6 * mib)
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4), listOf(5)), TopoPins.batches(t, (0..5).toList()))
        assertEquals(listOf(listOf(0), listOf(2, 3)), TopoPins.batches(t, listOf(0, 2, 3)))
    }
}
