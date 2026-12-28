package nz.bushline.app.topo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.download.sha256
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An edition of Topo50 with a level 0 block of 40 bytes at each of [places], for a phone that keeps its files in [root]. */
class TestEdition(private val root: File, val name: String, built: String, vararg val places: Pair<Int, Int>, slot: Int = 0) {
    private val body = 1000
    val pack = "TOPOPACK....$name".toByteArray().let { head ->
        ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).putInt(8, head.size)
        TopoPacks.Pack(slot, TopoPacks.Pointer("/topo/$name", body + 40L * places.size, built, null, head.size, sha256(head)), head)
    }

    fun block(at: Pair<Int, Int>) = "$name ${at.first} ${at.second}".padEnd(40).toByteArray()

    /** As TopoNative.tilesIn lists them. */
    fun tiles(which: Collection<Pair<Int, Int>> = places.asList()) = which.flatMap { at ->
        listOf(0L, at.first.toLong(), at.second.toLong(), body + 40L * places.indexOf(at), 40L)
    }.toLongArray()

    fun range(range: LongRange) = places.map(::block).reduce(ByteArray::plus).copyOfRange((range.first - body).toInt(), (range.last - body).toInt() + 1)

    /** An area's download, whole. */
    fun keep(pins: TopoPins, area: String, which: Collection<Pair<Int, Int>> = places.asList()) {
        pins.plan(area, listOf(TopoPins.Need(pack, tiles(which))))
        pins.fetch(area, { _, range -> range(range) }, {}) {}
    }

    /** The last launch had this as the server's newest. */
    fun live() {
        File(root, "topo").mkdirs()
        File(root, "topo/current.json").writeBytes(pack.description())
        File(root, "topo/$name.head").writeBytes(pack.head)
    }

    fun cache(which: Collection<Pair<Int, Int>> = places.asList()) = which.forEach { cached(it).apply { parentFile!!.mkdirs(); writeBytes(block(it)) } }
    fun cached(at: Pair<Int, Int>) = File(root, "cache/$name/0/${at.first}_${at.second}")
    fun kept(at: Pair<Int, Int>) = File(root, "pins/packs/$name/b/0/${at.first}_${at.second}")
}

class LocalTopoTest {
    @get:Rule val tmp = TemporaryFolder()
    private val old by lazy { TestEdition(tmp.root, "nz-topo50-20260901-aaaaaaaaaaaa.tpk", "2026-09-01", 1 to 1, 2 to 1) }
    private val new by lazy { TestEdition(tmp.root, "nz-topo50-20261213-bbbbbbbbbbbb.tpk", "2026-12-13", 1 to 1, 2 to 1) }
    private val wide by lazy { TestEdition(tmp.root, "nz-topo250-20261213-cccccccccccc.tpk", "2026-12-13", 1 to 1, slot = 1) }
    private val pins by lazy { TopoPins(File(tmp.root, "pins"), reserveBytes = 0, recent = File(tmp.root, "cache"), decoder = { _, _ -> 0L }) }
    private fun CoroutineScope.packs() = TopoPacks(File(tmp.root, "topo"), File(tmp.root, "cache"), null, { error("no network here") }, this, pins = pins)

    @Test fun everyEditionIsThereWhicheverTheMapShows(): Unit = runBlocking {
        old.keep(pins, "one")
        wide.keep(pins, "two")
        new.live()
        val packs = packs()
        val local = LocalTopo(packs, pins)
        assertEquals(listOf(old.name to true), local.editions().map { it.name to it.kept })
        packs.start()
        withTimeout(3000) { packs.packs.first { it.isNotEmpty() } }
        assertEquals(listOf(new.name to false, old.name to true), local.editions().map { it.name to it.kept })
        // With no signal the map goes over to what is kept, and the newest is still among them.
        packs.offline()
        val shown = withTimeout(3000) { packs.packs.first { it.first().pointer.name == old.name } }
        assertEquals(listOf(new.name to false, old.name to true), local.editions().map { it.name to it.kept })
        packs.centre(LatLon(-41.0, 175.0))
        new.cache()
        assertArrayEquals(new.block(1 to 1), local.block(new.name, 1, 1))
        assertArrayEquals(old.block(2 to 1), local.block(old.name, 2, 1))
        assertSame(shown, packs.packs.value)
    }

    @Test fun aBlockComesFromAnAreaBeforeTheCacheAndNeverFromTheNetwork() = runBlocking {
        new.keep(pins, "one", listOf(1 to 1))
        val local = LocalTopo(packs(), pins)
        assertTrue(local.has(new.name, 1, 1))
        assertFalse(local.has(new.name, 2, 1))
        assertNull(local.block(new.name, 2, 1))
        new.cache()
        new.cached(1 to 1).writeText("older")
        assertArrayEquals(new.block(1 to 1), local.block(new.name, 1, 1))
        // Reading keeps it from being the next to go.
        new.cached(2 to 1).setLastModified(1_000_000)
        assertArrayEquals(new.block(2 to 1), local.block(new.name, 2, 1))
        assertTrue(new.cached(2 to 1).lastModified() > 1_000_000)
        assertFalse(local.has(old.name, 1, 1))
        // It could not be read, so the area is to have it again. Other bytes are not the ones that failed.
        local.reject(new.name, 1, 1, old.block(1 to 1))
        assertTrue(new.kept(1 to 1).isFile)
        local.reject(new.name, 1, 1, new.block(1 to 1))
        assertFalse(new.kept(1 to 1).exists())
        assertEquals(40L, pins.status().areas.getValue("one").installed!!.missing)
    }

    @Test fun saysWhenWhatIsKeptChanges() = runBlocking {
        val packs = packs()
        val before = packs.keptChanges.value
        new.keep(pins, "one")
        val kept = packs.keptChanges.value
        assertNotEquals(before, kept)
        pins.remove("one")
        assertNotEquals(kept, packs.keptChanges.value)
        LocalTopo(packs, pins).changes.first()
    }
}
