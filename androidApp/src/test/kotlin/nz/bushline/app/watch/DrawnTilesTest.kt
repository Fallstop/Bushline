package nz.bushline.app.watch

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import nz.bushline.app.offline.AreaRecord
import nz.bushline.app.offline.AreaTopo
import nz.bushline.app.offline.TOPO_LAYER
import nz.bushline.app.topo.LocalTopo
import nz.bushline.app.topo.TestEdition
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.TopoPins
import nz.bushline.app.topo.WatchDrawing
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DrawnTilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val old by lazy { TestEdition(tmp.root, "nz-topo50-20261213-aaaaaaaaaaaa.tpk", "2026-12-13", 1 to 5, 2 to 5, 3 to 5) }
    private val new by lazy { TestEdition(tmp.root, "nz-topo50-20270110-bbbbbbbbbbbb.tpk", "2027-01-10", 1 to 5, 2 to 5, 3 to 5) }
    private val pins by lazy { TopoPins(File(tmp.root, "pins"), reserveBytes = 0, recent = File(tmp.root, "cache"), decoder = { _, _ -> 0L }) }
    private val drawing = Pretended()
    private val names = mutableMapOf<TileKey, ByteArray?>()
    private val log = mutableListOf<String>()

    /**
     * Draws a tile as the words "pack level/x/y". Tile x lies on the pack's column x / 10, and where x ends in 8 or 9 on
     * the next one too, which for 9 it only learns of from the first. A tile of a column that the pack does not have is sea.
     */
    private inner class Pretended : WatchDrawing {
        inner class Kit(val edition: TestEdition) { var level = -1; val blocks = HashSet<Triple<Int, Int, Int>>() }

        val told = mutableListOf<TestEdition>()
        val live = LinkedHashMap<Long, Kit>()
        val calls = mutableListOf<String>()
        /** Tiles and blocks, as `x/y`, that take the kit down. */
        val traps = mutableSetOf<String>()
        private var last = 0L

        override fun open(head: ByteArray): Long {
            val edition = told.firstOrNull { it.pack.head.contentEquals(head) } ?: return 0
            live[++last] = Kit(edition)
            return last
        }

        override fun begin(kit: Long, level: Int) = live[kit]?.also { it.level = level } != null

        override fun needs(kit: Long, x: Int, y: Int): IntArray {
            val k = live[kit] ?: return IntArray(0)
            fun lacks(tx: Int) = tx to y in k.edition.places && Triple(k.level, tx, y) !in k.blocks
            val lacking = (if (x % 10 < 8) listOf(x / 10) else listOf(x / 10, x / 10 + 1)).filter(::lacks)
            return (if (x % 10 == 9) lacking.take(1) else lacking).flatMap { listOf(it, y) }.toIntArray()
        }

        override fun add(kit: Long, tx: Int, ty: Int, block: ByteArray): Int {
            val k = live[kit] ?: return 0
            calls += "add $tx/$ty"
            if ("$tx/$ty" in traps) return 0.also { live -= kit }
            if (!block.contentEquals(k.edition.block(tx to ty))) return WatchDrawing.DAMAGED
            k.blocks += Triple(k.level, tx, ty)
            return WatchDrawing.ADDED
        }

        override fun tile(kit: Long, x: Int, y: Int): ByteArray? {
            val k = live[kit] ?: return null
            calls += "tile $x/$y"
            if ("$x/$y" in traps) return null.also { live -= kit }
            assertEquals(0, needs(kit, x, y).size)
            return if (x / 10 to y !in k.edition.places) SEA else if (x == PLAIN) ByteArray(0) else code(k.edition, TileKey(k.level, x, y))
        }

        override fun close(kit: Long) { live -= kit }
        fun all() = calls.toList().also { calls.clear() }
    }

    private fun code(edition: TestEdition, key: TileKey) = "${edition.name} ${key.level}/${key.x}/${key.y}".toByteArray()

    private fun labels(key: TileKey) = if (key in names) names[key] else ByteArray(0)
    private fun TestScope.tiles(topo: TopoPacks = packs(), names: (TileKey) -> ByteArray? = ::labels, clock: () -> Long = { currentTime }) =
        DrawnTiles(LocalTopo(topo, pins), drawing, names, backgroundScope, StandardTestDispatcher(testScheduler), clock, log::add)
    private fun TestScope.packs() = TopoPacks(File(tmp.root, "topo"), File(tmp.root, "cache"), null, { error("no network here") }, backgroundScope, pins = pins)
    private fun DrawnTiles.at(x: Int, level: Int = 0) = tile(TileKey(level, x, 5))
    private fun drawn(edition: TestEdition, x: Int, level: Int = 0, labels: ByteArray = ByteArray(0)) =
        code(edition, TileKey(level, x, 5)).let { byteArrayOf(it.size.toByte(), 0) + it + labels }

    private fun assertTile(want: ByteArray, tile: WatchTile) = assertArrayEquals(want, (tile as WatchTile.Drawn).bytes)
    private fun assertNone(tile: WatchTile) = assertEquals(WatchTile.NotHere, tile)

    @Test fun drawsFromTheNewestToldPackThatHasAllOfTheTile() = runTest {
        drawing.told += listOf(old, new)
        val untold = TestEdition(tmp.root, "nz-topo50-20270201-cccccccccccc.tpk", "2027-02-01", 1 to 5, 2 to 5, 3 to 5)
        untold.keep(pins, "a")
        new.keep(pins, "b", listOf(1 to 5))
        old.keep(pins, "c", listOf(1 to 5, 2 to 5))
        val tiles = tiles()
        assertNone(tiles.at(12))
        assertEquals(new.name, tiles.kept.first())
        assertTile(drawn(new, 12), tiles.at(12))
        assertEquals(new.name, (tiles.at(12) as WatchTile.Drawn).from)
        // Some of its ground is on the next column, which only the older pack has here.
        assertTile(drawn(old, 19), tiles.at(19))
        assertTile(drawn(old, 25), tiles.at(25))
        assertNone(tiles.at(29))
        assertNone(tiles.at(35))
        assertEquals(2, drawing.live.size)
    }

    @Test fun aPackThatIsNotToldIsAsGoodAsNone() = runTest {
        old.keep(pins, "a")
        val tiles = tiles()
        assertEquals("", tiles.kept.first())
        assertNone(tiles.at(12))
        // Not even its sea.
        assertNone(tiles.at(95))
        assertTrue(drawing.live.isEmpty())
    }

    @Test fun theNamesOfTheBaseFollowThePixels() = runTest {
        drawing.told += old
        old.keep(pins, "a")
        val tiles = tiles()
        tiles.kept.first()
        val label = byteArrayOf(9, 9, 2, 3, 80, 105, 107)
        names[TileKey(1, 12, 5)] = label
        assertTile(drawn(old, 12, 1, label), tiles.at(12, 1))
        assertTile(drawn(old, 12), tiles.at(12))
        // Plain paper has no pixels, but is a tile all the same.
        assertTile(byteArrayOf(0, 0), tiles.at(PLAIN))
        names[TileKey(0, PLAIN, 5)] = label
        assertTile(byteArrayOf(0, 0) + label, tiles.at(PLAIN))
        names[TileKey(0, 95, 5)] = label
        assertTile(byteArrayOf(4, 0) + SEA + label, tiles.at(95))
        assertTile(byteArrayOf(4, 0) + SEA, tiles.at(96))
        drawing.all()
        // Whether it has any cannot be told, so it is not drawn as if it had none.
        names[TileKey(0, 13, 5)] = null
        assertNone(tiles.at(13))
        assertEquals(emptyList<String>(), drawing.all())
    }

    @Test fun aTileThatLacksABlockCostsNoReading() = runTest {
        drawing.told += old
        old.keep(pins, "a", listOf(3 to 5))
        old.cache(listOf(1 to 5))
        val tiles = tiles()
        tiles.kept.first()
        assertNone(tiles.at(25))
        // Half of its ground is here.
        assertNone(tiles.at(18))
        assertEquals(emptyList<String>(), drawing.all())
        assertTile(drawn(old, 32), tiles.at(32))
        assertTile(drawn(old, 33), tiles.at(33))
        assertEquals(listOf("add 3/5", "tile 32/5", "tile 33/5"), drawing.all())
    }

    @Test fun aDamagedBlockGoesFromTheDiskSoThatItsAreaIsRepaired() = runTest {
        drawing.told += old
        old.keep(pins, "a")
        old.kept(1 to 5).writeText("x".repeat(40))
        val tiles = tiles()
        tiles.kept.first()
        assertNone(tiles.at(12))
        assertEquals(40L, pins.status().areas.getValue("a").installed!!.missing)
        assertNone(tiles.at(13))
        assertEquals(listOf("add 1/5"), drawing.all())
        assertTile(drawn(old, 25), tiles.at(25))
        old.keep(pins, "a")
        assertTile(drawn(old, 13), tiles.at(13))
        assertEquals("the kit is none the worse", 1, log.size)
    }

    @Test fun aKitThatDiesCostsItsTileAndNoOther() = runTest {
        drawing.told += old
        old.keep(pins, "a")
        val tiles = tiles()
        tiles.kept.first()
        drawing.traps += "12/5"
        assertTile(drawn(old, 11), tiles.at(11))
        assertNone(tiles.at(12))
        assertTile(drawn(old, 13), tiles.at(13))
        assertEquals(listOf("add 1/5", "tile 11/5", "tile 12/5", "add 1/5", "tile 13/5"), drawing.all())
        assertNone(tiles.at(12))
        // The same at another level is another tile.
        drawing.traps.clear()
        assertTile(drawn(old, 12, 1), tiles.at(12, 1))
        // A block takes every tile on it along, and is not tried for each.
        drawing.all()
        drawing.traps += "3/5"
        for (x in 30..35) assertNone(tiles.at(x))
        assertEquals(listOf("add 3/5"), drawing.all())
        assertTile(drawn(old, 14), tiles.at(14))
        // Each has cost memory, so it does not go on for ever.
        drawing.traps += listOf("15/5", "16/5")
        assertNone(tiles.at(15))
        assertTile(drawn(old, 14), tiles.at(14))
        assertNone(tiles.at(16))
        drawing.all()
        assertNone(tiles.at(14))
        assertEquals(emptyList<String>(), drawing.all())
    }

    @Test fun aKitKeepsItsBlocksUntilItHasRested() = runTest {
        drawing.told += old
        old.keep(pins, "a")
        val tiles = tiles()
        tiles.kept.first()
        assertTrue(drawing.live.isEmpty())
        for (x in 10..17) tiles.at(x)
        assertEquals(1, drawing.all().count { it.startsWith("add") })
        tiles.at(12, 1)
        tiles.at(12)
        assertEquals(listOf("add 1/5", "tile 12/5", "tile 12/5"), drawing.all())
        advanceTimeBy(9_000)
        tiles.at(12)
        advanceTimeBy(9_000)
        assertEquals(1, drawing.live.size)
        advanceTimeBy(2_000)
        assertTrue(drawing.live.isEmpty())
        tiles.at(12)
        assertEquals(1, drawing.live.size)
        tiles.rest()
        runCurrent()
        assertTrue(drawing.live.isEmpty())
        assertEquals(listOf("cold kit for ${old.name}: open in 0 ms, 1 blocks read in 0 ms, first tile in 0 ms"), log.toSet().toList())
        assertEquals(2, log.size)
    }

    @Test fun twoKitsHoldBlocksAtMost() = runTest {
        val third = TestEdition(tmp.root, "nz-topo50-20270201-cccccccccccc.tpk", "2027-02-01", 1 to 5, 2 to 5, 3 to 5)
        drawing.told += listOf(old, new, third)
        old.keep(pins, "a", listOf(1 to 5))
        new.keep(pins, "b", listOf(2 to 5))
        third.keep(pins, "c", listOf(3 to 5))
        val tiles = tiles()
        tiles.kept.first()
        for ((x, from) in listOf(12 to old, 22 to new, 32 to third, 12 to old)) {
            assertTile(drawn(from, x), tiles.at(x))
            assertTrue(drawing.live.values.count { it.blocks.isNotEmpty() } <= 2)
        }
        drawing.all()
        // Asking the newer ones first costs the older one nothing of what it has.
        assertTile(drawn(old, 13), tiles.at(13))
        assertTile(drawn(new, 23), tiles.at(23))
        assertEquals(listOf("tile 13/5", "tile 23/5"), drawing.all())
    }

    @Test fun theEditionIsOfTheNewestToldPackThatAnAreaKeeps() = runTest {
        drawing.told += listOf(old, new)
        new.live()
        new.cache()
        val packs = packs()
        val tiles = tiles(packs)
        val said = mutableListOf<String>()
        backgroundScope.launch { tiles.kept.collect { if (it != said.lastOrNull()) said += it } }
        // The disk is read in real time, and a limit here would be in the test's own, which flies.
        suspend fun until(count: Int) { while (said.size < count) kotlinx.coroutines.delay(1) }
        until(1)
        packs.start()
        packs.packs.first { it.isNotEmpty() }
        while (tiles.at(12) !is WatchTile.Drawn) kotlinx.coroutines.delay(1)
        assertEquals("the cache may go at any time", listOf(""), said)
        old.keep(pins, "a")
        until(2)
        new.keep(pins, "b", listOf(3 to 5))
        until(3)
        pins.remove("b")
        until(4)
        pins.remove("a")
        until(5)
        assertEquals(listOf("", old.name, new.name, old.name, ""), said)
    }

    @Test fun anAreaBeingUpdatedHasNoLessThanBefore() = runTest {
        drawing.told += listOf(old, new)
        old.keep(pins, "a")
        val ring = AreaPlanner.bounds(Bounds(172.9, -40.9, 173.0, -40.8))
        val areas = AreaTopo(pins) { head, _, _, _, _ -> listOf(old, new).first { it.pack.head.contentEquals(head) }.tiles() }
        val record = AreaRecord("a", "Hut", ring, setOf(TOPO_LAYER), 1, wanted = false)
        assertNull(areas.offer(record, pins.status().areas["a"], listOf(old.pack)))
        // The server has the next edition.
        assertEquals(120L, areas.offer(record, pins.status().areas["a"], listOf(new.pack)))
        new.live()
        val packs = packs().apply { start() }
        packs.packs.first { it.isNotEmpty() }
        val tiles = tiles(packs)
        assertEquals(old.name, tiles.kept.first())
        areas.plan("a", listOf(new.pack), ring)
        assertTile(drawn(old, 12), tiles.at(12))
        var blocks = 0
        pins.fetch("a", { _, range ->
            // One block to a request, to stand in the middle of it.
            new.range(range).also { if (blocks++ == 0) assertTile(drawn(old, 12), tiles.at(12)) }
        }, {}, { _, _, _ -> listOf(12, 25, 35).forEach { assertTrue(tiles.at(it) is WatchTile.Drawn) } }) {}
        assertTile(drawn(new, 12), tiles.at(12))
        assertEquals(new.name, tiles.kept.first())
        for (x in listOf(12, 25, 35)) assertTile(drawn(new, x), tiles.at(x))
        assertFalse(old.kept(1 to 5).exists())
    }

    @Test fun closeInItIsDrawnAndFurtherOutItIsTheBases() = runTest {
        drawing.told += old
        old.keep(pins, "a")
        val wide = byteArrayOf(2, 0, 5, 6)
        val label = byteArrayOf(1, 1, 4, 0)
        val bytes = TestPack.of(mapOf(TileKey(0, 130, 130) to byteArrayOf(0, 0) + label, TileKey(3, 130, 130) to wide))
        val base = GridPack.open(File(tmp.root, "nz-watch-base-20261228-0123456789ab.tpk").apply { writeBytes(bytes) }, TestPack.headBytes(bytes))
        val held = MutableStateFlow<WatchBase.Held?>(WatchBase.Held(null))
        val from = BaseTiles(held)
        // No time passes, so no kit goes for having rested.
        val phone = PhoneTiles(from, tiles(names = from::names, clock = { 0 }))
        assertEquals("no names, so no map", Holding(0, 0), phone.holding.first())
        assertNone(phone.tile(TileKey(0, 12, 5)))
        held.value = WatchBase.Held(base)
        assertEquals(Holding(PhoneTiles.edition(base.name, old.name), 0x108), phone.holding.first())
        assertTile(drawn(old, 12), phone.tile(TileKey(0, 12, 5)))
        assertTile(byteArrayOf(4, 0) + SEA + label, phone.tile(TileKey(0, 130, 130)))
        assertTile(wide, phone.tile(TileKey(3, 130, 130)))
        assertEquals(WatchTile.Sea, phone.tile(TileKey(3, 131, 130)))
        assertNone(phone.tile(TileKey(8, 1, 5)))
        assertNone(phone.tile(TileKey(255, 1, 5)))
        // Whoever listened has stopped: the watch app is closed.
        assertEquals(1, drawing.live.size)
        phone.holding.first()
        runCurrent()
        assertTrue(drawing.live.isEmpty())
    }

    private companion object {
        val SEA = byteArrayOf(1, 2, 3, 4)
        const val PLAIN = 24
    }
}
