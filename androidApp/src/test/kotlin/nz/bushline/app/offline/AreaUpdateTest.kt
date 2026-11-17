package nz.bushline.app.offline

import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.DownloadStopped
import nz.bushline.app.download.DownloadStore
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.tileapi.AreaStore
import nz.bushline.app.tileapi.FakeRelease
import nz.bushline.app.tileapi.MetadataClient
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AreaUpdateTest {
    private val ring = AreaPlanner.bounds(Bounds(-170.0, 5.0, -10.0, 70.0))

    private val noRasterTopo = listOf("aerial" to "avif", "elevation" to "png", "osm" to "mvt")

    @Test fun newerReleaseOffersExactlyTheChangedArchivesAndInstallsOnlyThose() = FakeRelease(noRasterTopo).use { fake ->
        val root = Files.createTempDirectory("area-update").toFile()
        val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
        val metadata = MetadataClient(transport, File(root, "metadata"))
        val areas = AreaStore(DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0), metadata)
        val r1 = metadata.refresh()
        val layers = r1.indices.map { it.layer.id }.toSet()
        val rec = AreaRecord("a1", "Test", ring, layers, 1, wanted = false)
        areas.install("a1", "r1.1", AreaPlanner.plan(r1.indices, ring, AreaQuotes.ALL_ZOOMS), r1)
        val decode = { _: String, m: nz.bushline.shared.download.HostedManifest -> metadata.decode(m.sourceManifestJson.encodeToByteArray()) }

        assertTrue("same release offers nothing", AreaUiBuilder.offers(mapOf("a1" to rec), StoreSnap.read(areas, decode), r1).isEmpty())

        // The server publishes r2, in which cell (0, 0) of every layer changed.
        FakeRelease(noRasterTopo, release = "r2", changed = setOf(0 to 0)).use { next -> fake.paths.putAll(next.paths) }
        val r2 = metadata.refresh()
        val snap = StoreSnap.read(areas, decode)
        val offer = AreaUiBuilder.offers(mapOf("a1" to rec), snap, r2).getValue("a1")
        val changed = r2.indices.map { i -> i.cells.single { it.x == 0 && it.y == 0 }.archive.blob }
        assertEquals("r2", offer.release)
        assertEquals(changed.sumOf { it.bytes }, offer.downloadBytes)
        assertEquals("one changed cell per layer", 3, offer.changed)

        val before = fake.server.requestCount
        val plan = AreaPlanner.plan(r2.indices, ring, AreaQuotes.ALL_ZOOMS, snap.hashes, snap.installed.getValue("a1").hashes)
        // Prepared first, as the app does, so the job and its space check exist before any transfer.
        try { areas.install("a1", "r2.2", plan, r2, check = { throw DownloadStopped(DownloadState.PAUSED) }) } catch (_: DownloadStopped) {}
        assertEquals("r1.1", areas.store.installedManifest("a1")!!.revision)
        val job = areas.store.jobs().single().manifest
        areas.store.installBlocking(job)
        areas.refresh()
        val objectRequests = (0 until fake.server.requestCount).map { fake.server.takeRequest().path!! }.drop(before).filter { it.startsWith("/v1/o/") }
        assertEquals(changed.map { "/v1/o/${it.sha256}.pmtiles" }.toSet(), objectRequests.toSet())
        assertEquals("r2.2", areas.store.installedManifest("a1")!!.revision)
        assertTrue(AreaUiBuilder.offers(mapOf("a1" to rec), StoreSnap.read(areas, decode), r2).isEmpty())
        // A receipt whose record was lost is adopted, framed by the cells it holds.
        val adopted = AreaUiBuilder.orphans(StoreSnap.read(areas, decode), emptySet()).single()
        assertEquals("a1", adopted.id); assertEquals(layers, adopted.layers)
        assertTrue(AreaUiBuilder.orphans(StoreSnap.read(areas, decode), setOf("a1")).isEmpty())
        areas.close(); areas.store.close()
    }

    @Test fun areasMadeWithTheRasterTopo50KeepTheirOtherLayersAndAreOfferedTopo() = FakeRelease().use { fake ->
        val root = Files.createTempDirectory("area-retired").toFile()
        val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
        val metadata = MetadataClient(transport, File(root, "metadata"))
        val areas = AreaStore(DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0), metadata)
        val r1 = metadata.refresh()
        areas.install("a1", "r1.1", AreaPlanner.plan(r1.indices, ring, AreaQuotes.ALL_ZOOMS), r1)
        val decode = { _: String, m: nz.bushline.shared.download.HostedManifest -> metadata.decode(m.sourceManifestJson.encodeToByteArray()) }
        val adopted = AreaUiBuilder.orphans(StoreSnap.read(areas, decode), emptySet()).single()
        assertEquals("its raster Topo50 now asks for the vector Topo", setOf("aerial", TOPO_LAYER, "osm"), adopted.layers)
        val rec = adopted.copy(ring = ring)

        FakeRelease(release = "r2", changed = setOf(0 to 0)).use { next -> fake.paths.putAll(next.paths) }
        val r2 = metadata.refresh()
        val offer = AreaUiBuilder.offers(mapOf("a1" to rec), StoreSnap.read(areas, decode), r2).getValue("a1")
        val changed = r2.indices.filter { it.layer.id != "topo50" }.map { i -> i.cells.single { it.x == 0 && it.y == 0 }.archive.blob }
        assertEquals("the raster Topo50 is not downloaded again", changed.sumOf { it.bytes }, offer.downloadBytes)
        assertEquals(2, offer.changed)
        assertFalse(offer.topo)

        val withTopo = AreaUiBuilder.offers(mapOf("a1" to rec), StoreSnap.read(areas, decode), r1) { 500L }.getValue("a1")
        assertEquals("a Topo offer stands on its own when the release is unchanged", 500L, withTopo.downloadBytes)
        assertTrue(withTopo.topo); assertTrue(withTopo.topoFirst); assertEquals(0, withTopo.changed)
        areas.close(); areas.store.close()
    }

    @Test fun recordsRoundTripAndRejectBadIds() {
        val r = AreaRecord("a1x-2", "Tōtaranui \"north\"", ring, setOf("osm", TOPO_LAYER), 42, wanted = true, next = 3, updateRequested = true)
        assertEquals(r, AreaRecords.parse(AreaRecords.encode(r)))
        assertEquals("a raster Topo50 record reads as Topo", r, AreaRecords.parse(AreaRecords.encode(r.copy(layers = setOf("osm", "topo50")))))
        assertThrows(IllegalArgumentException::class.java) { AreaRecords.parse(AreaRecords.encode(r.copy(id = "../x"))) }
        val dir = Files.createTempDirectory("records").toFile()
        val store = AreaRecords(dir)
        store.save(r); File(dir, "junk.json").writeText("{")
        assertEquals(mapOf(r.id to r), store.load())
        store.delete(r.id)
        assertTrue(store.load().isEmpty())
        assertTrue(Regex("[a-z0-9][a-z0-9._-]{0,63}").matches(AreaRecords.newId(System.currentTimeMillis(), -1)))
    }
}
