package nz.bushline.app.offline

import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.tileapi.FakeRelease
import nz.bushline.app.tileapi.MetadataClient
import nz.bushline.app.topo.TopoIndex
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.TopoPins
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AreaTopoTest {
    private val ring = AreaPlanner.bounds(Bounds(172.9, -40.9, 173.0, -40.8))
    private val main = FakePack("nz-topo50-a.tpk", slot = 0)
    private val overview = FakePack("nz-topo250-a.tpk", slot = 1)
    private val tilesByPack = mapOf(main.name to main.tiles(0 to 100, 100 to 50, 900 to 25), overview.name to overview.tiles(0 to 300))
    private val boxes = mutableListOf<List<Double>>()
    private val index = TopoIndex { head, w, s, e, n ->
        boxes += listOf(w, s, e, n)
        listOf(main, overview).firstOrNull { it.pack.head.contentEquals(head) }?.let { tilesByPack.getValue(it.name) }
    }
    private val pins = TopoPins(Files.createTempDirectory("area-topo").toFile(), reserveBytes = 0)
    private val topo = AreaTopo(pins, index)
    private val packs = listOf(main.pack, overview.pack)

    @Test fun anUnreadablePackIsRetriedAndCannotPublishAnEmptyOrPartialPlan() {
        var broken = true
        val flaky = AreaTopo(pins) { head, _, _, _, _ ->
            if (head.contentEquals(main.pack.head)) main.tiles(0 to 10)
            else if (broken) null else overview.tiles(30 to 20)
        }
        assertNull(flaky.quote(packs, ring))
        assertThrows(java.io.IOException::class.java) { flaky.plan("a1", packs, ring) }
        assertTrue(pins.status().areas.isEmpty())
        broken = false
        assertEquals(30L, flaky.quote(packs, ring)!!.bytes)
        flaky.plan("a1", packs, ring)
        assertEquals(2, pins.status().areas.getValue("a1").pending!!.tiles)
        val empty = AreaTopo(pins) { _, _, _, _, _ -> LongArray(0) }
        assertEquals(0, empty.quote(packs, ring)!!.cells)
        assertThrows(java.io.IOException::class.java) { empty.plan("a2", packs, ring) }
    }

    @Test fun quoteIsBothPacksTilesInTheBoxLessWhatOtherAreasKeep() {
        val q = topo.quote(packs, ring)!!
        assertEquals(TOPO_LAYER, q.id)
        assertEquals(4, q.cells)
        assertEquals(475L, q.bytes)
        assertEquals(475L, q.downloadBytes)
        assertEquals(listOf(172.9, -40.9, 173.0, -40.8), boxes.first().map { Math.round(it * 10) / 10.0 })

        pins.plan("a1", listOf(TopoPins.Need(main.pack, main.tiles(0 to 100))))
        pins.fetch("a1", main::get, {}) {}
        val after = topo.quote(packs, ring)!!
        assertEquals(475L, after.bytes)
        assertEquals("the 100 bytes another area keeps are not downloaded again", 375L, after.downloadBytes)
        assertNull("no packs known, no Topo to offer", topo.quote(emptyList(), ring))
    }

    @Test fun offersTheWholeTopoForANewPackAndNothingWhenCurrent() {
        val rec = AreaRecord("a1", "Test", ring, setOf("osm", TOPO_LAYER), 1, wanted = false)
        assertEquals("an area with no Topo yet is offered all of it", 475L, topo.offer(rec, null, packs))

        topo.plan("a1", packs, ring)
        assertNull("nothing is offered while a download is planned", topo.offer(rec, pins.status().areas["a1"], packs))
        pins.fetch("a1", { url, range -> listOf(main, overview).first { it.pack.pointer.url == url }.get(url, range) }, {}) {}
        assertNull(topo.offer(rec, pins.status().areas["a1"], packs))
        assertEquals(475L, topo.installed(pins.status().areas["a1"])!!.bytes)

        val newer = FakePack("nz-topo50-b.tpk", slot = 0)
        val withNewer = AreaTopo(pins) { _, _, _, _, _ -> newer.tiles(0 to 100, 100 to 50) }
        assertEquals("tiles cannot be matched across packs: the full size", 150L, withNewer.offer(rec, pins.status().areas["a1"], listOf(newer.pack)))
        assertNull("areas without Topo are never offered it", topo.offer(rec.copy(layers = setOf("osm")), null, packs))
    }

    @Test fun offlineTheNewestKeptPackDrawsWhenNoAreaKeepsTheNewest() {
        val latest = mapOf(0 to "new50.tpk", 1 to "new250.tpk")
        assertEquals(latest, TopoPacks.offlineChoice(latest, emptyList()))
        val kept = listOf(TopoPins.Kept("old50.tpk", 0, "2026-10-01"), TopoPins.Kept("older50.tpk", 0, "2026-09-01"), TopoPins.Kept("new250.tpk", 1, "2026-11-01"))
        assertEquals(mapOf(0 to "old50.tpk", 1 to "new250.tpk"), TopoPacks.offlineChoice(latest, kept))
        assertEquals("the newest wins when an area keeps it", latest, TopoPacks.offlineChoice(latest, kept + TopoPins.Kept("new50.tpk", 0, "2026-11-01")))
        assertEquals(mapOf(0 to "old50.tpk"), TopoPacks.offlineChoice(emptyMap(), kept.take(1)))
        val all = kept + TopoPins.Kept("new50.tpk", 0, "2026-11-01")
        assertEquals(mapOf(0 to "older50.tpk", 1 to "new250.tpk"), TopoPacks.offlineChoice(latest, all, setOf("older50.tpk")))
        assertEquals(latest, TopoPacks.offlineChoice(latest, all, setOf("old50.tpk", "new50.tpk")))
    }

    @Test fun chooserOffersTopoInsteadOfTheRasterTopo50() = FakeRelease().use { fake ->
        val root = Files.createTempDirectory("quoting").toFile()
        val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
        val release = MetadataClient(transport, File(root, "metadata")).refresh()
        assertTrue(release.indices.any { it.layer.id == "topo50" })
        val frame = AreaPlanner.bounds(Bounds(-170.0, 5.0, -10.0, 70.0))
        val q = Quoting(AreaDraft(frame), release, emptySet(), emptySet(), null, packs).compute(null, topo::quote)!!

        assertNull(q.problem)
        assertNull("the raster Topo50 is never quoted", q.quote!!.layer("topo50"))
        assertEquals(setOf("aerial", "osm", TOPO_LAYER), q.selected)
        assertEquals(q.quote!!.plan!!.totalBytes + 475, q.totalBytes)
        assertEquals(q.quote!!.plan!!.downloadBytes + 475, q.downloadBytes)

        val off = Quoting(AreaDraft(frame, layers = setOf("osm")), release, emptySet(), emptySet(), null, packs).compute(null, topo::quote)!!
        assertEquals(setOf("osm"), off.selected)
        assertEquals(off.quote!!.plan!!.downloadBytes, off.downloadBytes)
        assertNotNull("still shown as a chip", off.quote!!.layer(TOPO_LAYER))

        val unknown = Quoting(AreaDraft(frame), release, emptySet(), emptySet(), null).compute(null, topo::quote)!!
        assertNull("no Topo until its packs are known", unknown.quote!!.layer(TOPO_LAYER))
    }
}
