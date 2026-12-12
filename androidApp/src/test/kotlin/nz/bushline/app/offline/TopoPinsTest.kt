package nz.bushline.app.offline

import kotlinx.coroutines.flow.first
import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.DownloadStopped
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.TopoPins
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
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
    @Test fun aNewAreaAdoptsOnlyReadableCacheFilesAndRepairsTheRest() {
        val p = FakePack("nz-topo50-a.tpk")
        val cache = File(dir, "recent")
        val files = File(cache, "${p.name}/1").apply { mkdirs() }
        val tiles = p.tiles(110 to 10, 120 to 10, 130 to 10, 140 to 10)
        File(files, "0_0").writeBytes(p.bytes.copyOfRange(110, 120))
        File(files, "1_0").writeBytes(ByteArray(10))
        File(files, "2_0").writeBytes(ByteArray(9))
        val pins = TopoPins(dir, reserveBytes = 0, recent = cache) { head, batch ->
            assertArrayEquals(p.pack.head, head)
            assertEquals(2, batch.size)
            assertArrayEquals(p.bytes.copyOfRange(110, 120), batch[0])
            2L
        }
        assertEquals(20L, pins.missingBytes(p.name, tiles))
        val needs = listOf(TopoPins.Need(p.pack, tiles))
        pins.plan("new", needs)
        assertEquals(30L, pins.status().areas.getValue("new").pending!!.fetch)
        assertFalse(File(files, "0_0").exists())
        assertFalse(File(files, "1_0").exists())
        // Process death between adopting the recent tile and starting the download.
        val reopened = pins()
        reopened.fetch("new", p)
        assertEquals(listOf(120L..149L), p.requests)
        assertEquals(40L, reopened.status().keptBytes)
        for (i in 0..3) assertArrayEquals(p.bytes.copyOfRange(110+i*10, 120+i*10), reopened.block(p.name, 1, i, 0, 10))
    }

    @Test fun explicitCheckDecodesBoundedBatchesAndRejectsOnlyTheDamagedBlocks() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        val tiles = p.tiles(*(0..34).map { i -> 100 + i * 20 to 20 }.toTypedArray())
        pins.plan("a", listOf(TopoPins.Need(p.pack, tiles)))
        pins.fetch("a", p)
        val batches = mutableListOf<Int>()
        var bytes = 0L
        pins.verify("a", {}, { bytes += it }) { head, batch ->
            assertArrayEquals(p.pack.head, head)
            batches.add(batch.size)
            1L shl (batch.size - 1)
        }
        assertEquals(listOf(32, 3), batches)
        assertEquals(700L, bytes)
        assertEquals(40L, pins.missingBytes(p.name, tiles))
        assertNull(pins.block(p.name, 1, 31, 0, 20))
        assertNull(pins.block(p.name, 1, 34, 0, 20))
        assertThrows(IOException::class.java) { pins.verify("a", {}, {}) { _, _ -> -1L } }
        assertEquals(40L, pins.missingBytes(p.name, tiles))
    }

    @Test fun indexRepairCanReuseEveryBlockIncludingAnotherAreas() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        val need = listOf(TopoPins.Need(p.pack, p.tiles(100 to 20)))
        for (id in listOf("one", "two")) {
            pins.plan(id, need)
            pins.fetch(id, p)
        }
        p.requests.clear()
        for (name in listOf("head", "pack.json")) {
            assertFalse(pins.status().areas.getValue("one").installed!!.missingIndex)
            val file = File(dir, "packs/${p.name}/$name")
            file.writeBytes(ByteArray(file.length().toInt()))
            pins.verify("one", {}, {}) { _, _ -> error("Never decode against a broken index") }
            for (area in pins.status().areas.values) {
                assertTrue(area.installed!!.missingIndex)
                assertEquals(0L, area.installed.missing)
            }
            pins.plan("one", need)
            pins.fetch("one", p)
            assertTrue(p.requests.isEmpty())
            assertArrayEquals(p.pack.head, pins.pack(p.name)!!.head)
            assertFalse(pins.status().areas.getValue("two").installed!!.missingIndex)
        }
    }

    @Test fun malformedReceiptDoesNotGiveAnotherAreasCleanupPermissionToDeleteItsTiles() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        val first = listOf(TopoPins.Need(p.pack, p.tiles(300 to 10)))
        val other = listOf(TopoPins.Need(p.pack, longArrayOf(1, 7, 0, 400, 12)))
        pins.plan("one", first)
        pins.fetch("one", p)
        pins.plan("two", other)
        pins.fetch("two", p)
        p.requests.clear()
        val have = File(dir, "areas/one.have")
        val damaged = have.readBytes().apply { this[lastIndex-33] = (this[lastIndex-33].toInt() xor 1).toByte() }
        have.writeBytes(damaged)
        assertNull(pins.status().areas.getValue("one").installed)
        pins.remove("two")
        assertArrayEquals(p.bytes.copyOfRange(300,310), pins.block(p.name,1,0,0,10))
        pins.plan("two", other)
        pins.fetch("two", p)
        p.requests.clear()
        val header = "bushline-topo-pins 1 0\n"
        val row = "${p.name} 1\n1 0 0 300 10\n"
        for (damage in listOf("", header, header + "${p.name} 0\n", header + row + row, header + "${p.name} 2147483647\n",
            header + "${p.name} -1\n", header + row.dropLast(1), header + row.replace("300", "-300"),
            header + row.replace("300", Long.MAX_VALUE.toString()), header + row.replace(" 10", " 0"),
            header + row.replace("1 0 0", "9 0 0"), header + row.replace("1 0 0", "1 0 2147483648"))) {
            have.writeText(damage)
            assertNull(damage, pins.status().areas.getValue("one").installed)
        }
        pins.remove("two")
        assertArrayEquals(p.bytes.copyOfRange(300,310), pins.block(p.name,1,0,0,10))
        pins.plan("one", first)
        pins.fetch("one", p)
        assertTrue(p.requests.isEmpty())
        assertEquals(10L, pins.status().keptBytes)
        assertNull(pins.block(p.name,1,7,0,12))
    }

    @Test fun aLegacyHeaderNeedsToPassTheActualDecoderAndCanBeRepairedLocally() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = TopoPins(dir, reserveBytes = 0, legacyIndex = { it.contentEquals(p.pack.head) })
        val first = listOf(TopoPins.Need(p.pack, p.tiles(300 to 10)))
        pins.plan("one", first)
        pins.fetch("one", p)
        val folder = File(dir, "packs/${p.name}")
        File(folder, "pack.json").writeText("""{"url":"${p.pack.pointer.url}","slot":0,"bytes":4000}""")
        requireNotNull(pins.pack(p.name))
        File(folder, "head").writeBytes(p.pack.head.copyOf().apply { this[lastIndex] = 0 })
        pins.verify("one", {}, {}) { _, _ -> error("Untrusted index") }
        assertTrue(pins.status().areas.getValue("one").installed!!.missingIndex)
        p.requests.clear()
        pins.plan("one", first)
        pins.fetch("one", p)
        assertTrue(p.requests.isEmpty())
        assertFalse(pins.status().areas.getValue("one").installed!!.missingIndex)
    }

    @Test fun pendingIndexIsCheckedAndAnUnreadableRangeNeverReachesTheNetwork() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        val list = listOf(TopoPins.Need(p.pack, p.tiles(300 to 10)))
        pins.plan("one", list)
        File(dir, "packs/${p.name}/head").delete()
        assertTrue(pins.status().areas.getValue("one").pending!!.missingIndex)
        assertThrows(IOException::class.java) { pins.fetch("one", p) }
        pins.plan("one", list)
        val plan = File(dir, "areas/one.next")
        plan.writeText("bushline-topo-pins 1 0\n${p.name} 1\n1 0 0 3999 10\n")
        assertThrows(IOException::class.java) { pins.fetch("one", p) }
        plan.writeText("bushline-topo-pins 1 0\n")
        assertThrows(IOException::class.java) { pins.fetch("one", p) }
        assertTrue(p.requests.isEmpty())
        assertNull(pins.status().areas.getValue("one").installed)
    }

    @Test fun anExitingWorkerCannotReadOrEvictAnotherEditionInTheSameSlot() = kotlinx.coroutines.runBlocking {
        val a = FakePack("nz-topo50-old.tpk", built = "2026-09-01")
        val b = FakePack("nz-topo50-newer.tpk")
        val pins = pins()
        val packs = TopoPacks(File(dir, "local"), File(dir, "cache"), null, { error("unexpected network") }, this, pins = pins)
        fun keep(p: FakePack, area: String) {
            pins.plan(area, listOf(TopoPins.Need(p.pack, p.tiles(200 to 40))))
            pins.fetch(area, p)
        }
        keep(a, "one")
        packs.offline()
        suspend fun source(name: String) = kotlinx.coroutines.withTimeout(3000) {
            packs.packs.first { it.firstOrNull()?.pointer?.name == name }.single().source
        }
        val old = source(a.name)
        assertArrayEquals(a.bytes.copyOfRange(200,240), packs.block(old, 1, 0, 0, 200, 40))
        keep(b, "two")
        val current = source(b.name)
        assertNotEquals(old, current)
        val bytes = b.bytes.copyOfRange(200,240)
        assertNull(packs.block(old, 1, 0, 0, 200, 40))
        packs.reject(old, 1, 0, 0, bytes)
        assertArrayEquals(bytes, packs.block(current, 1, 0, 0, 200, 40))
    }

    @Test fun twoTripsKeepTheirOwnEditionsWhenPanningOffline() = kotlinx.coroutines.runBlocking {
        val west = FakePack("old.tpk", built = "2026-09-01")
        val east = FakePack("current.tpk")
        val overview = FakePack("wide.tpk", slot = 1)
        val pins = pins()
        for (p in listOf(west, east, overview)) {
            pins.plan(p.name, listOf(TopoPins.Need(p.pack, p.tiles(200 to 40))))
            pins.fetch(p.name, p)
        }
        val packs = TopoPacks(File(dir, "local"), File(dir, "cache"), null, { error("unexpected network") }, this, pins = pins)
        val left = TopoPacks.Footprint(AreaPlanner.bounds(Bounds(172.0, -42.0, 173.1, -41.0)), listOf(west.name))
        val right = TopoPacks.Footprint(AreaPlanner.bounds(Bounds(172.9, -42.0, 174.0, -41.0)), listOf(east.name))
        suspend fun shown(p: FakePack) = kotlinx.coroutines.withTimeout(3000) {
            packs.packs.first { it.firstOrNull()?.pointer?.name == p.name }
        }
        packs.centre(LatLon(-41.5, 172.5))
        packs.coverage(listOf(left, right))
        packs.offline()
        val first = shown(west)
        assertEquals(overview.name, first[1].pointer.name)
        packs.centre(LatLon(-41.5, 173.0)) // overlap: newer wins
        assertSame(first[1], shown(east)[1])
        packs.centre(LatLon(-41.5, 172.5))
        val back = shown(west)
        assertArrayEquals(west.bytes.copyOfRange(200, 240), packs.block(back[0].source, 1, 0, 0, 200, 40, true))
        pins.remove(west.name)
        assertSame(first[1], shown(east)[1])
    }

    private val dir = Files.createTempDirectory("topo-pins").toFile()
    private fun pins() = TopoPins(dir, reserveBytes = 0)
    private fun TopoPins.fetch(id: String, p: FakePack) = fetch(id, p::get, {}) {}
    private fun blocks(p: FakePack) = File(dir, "packs/${p.name}/b").walkTopDown().filter { it.isFile }.map { it.name }.toSet()

    @Test fun aRejectedTileIsRepairableInEveryAreaWithoutEvictingItsNeighbours() {
        val p = FakePack("nz-topo50-a.tpk")
        val pins = pins()
        val need = listOf(TopoPins.Need(p.pack, p.tiles(102 to 20, 250 to 30)))
        listOf("a", "b").forEach { pins.plan(it, need); pins.fetch(it, p) }
        val bad = ByteArray(30)
        pins.reject(p.name, 1, 1, 0, bad)
        assertEquals(50L, pins.status().keptBytes)
        val file = File(dir, "packs/${p.name}/b/1/1_0")
        file.writeBytes(bad)
        pins.reject(p.name, 1, 1, 0, bad)
        val damaged = pins.status()
        assertEquals(20L, damaged.keptBytes)
        assertEquals(listOf(30L, 30L), damaged.areas.values.map { it.installed?.missing })
        assertNull(pins.block(p.name, 1, 1, 0, 30))
        p.requests.clear()
        pins.plan("a", need)
        pins.fetch("a", p)
        assertEquals(listOf(250L..279L), p.requests)
        pins.reject(p.name, 1, 1, 0, bad)
        assertEquals(50L, pins.status().keptBytes)
        assertEquals(0L, pins.status().areas.getValue("b").installed!!.missing)
        assertArrayEquals(p.bytes.copyOfRange(250, 280), file.readBytes())
    }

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
