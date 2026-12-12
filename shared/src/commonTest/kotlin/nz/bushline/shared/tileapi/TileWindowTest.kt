package nz.bushline.shared.tileapi

import kotlinx.serialization.json.JsonObject
import nz.bushline.shared.download.AreaRelease
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.download.ObjectRef
import nz.bushline.shared.offline.AreaQuotes
import kotlin.test.*

class TileWindowTest {
    private val overview = Blob("a".repeat(64), 1000)
    private val cell = Blob("b".repeat(64), 2000)
    private val sample = Blob("c".repeat(64), 212)
    private val layer = Layer("nz1", "elevation", "Heights", emptyList(), 0, 13,
        Bounds(-180.0, -85.0, 180.0, 85.0), "", "raster", "webp", "none", 512, 1,
        Archive(overview, 0, 0), JsonRef("index", overview), 1, emptySet(), JsonObject(emptyMap()))
    private val index = CellIndex(layer, listOf(Cell(1, 1, Archive(cell, 1, 13), emptyList())))
    private val ring = AreaPlanner.bounds(Bounds(172.99, -42.001, 173.0, -42.0))

    @Test fun allCoveredLevelsStayAvailableAndLargeSelectionsUseArchives() {
        val scope = assertNotNull(TileWindow.find(index, ring))
        assertEquals((0..13).toSet(), scope.tiles.map { it.z }.toSet())
        assertEquals(setOf(overview.sha256, cell.sha256), scope.archives)
        assertNull(TileWindow.find(index, AreaPlanner.bounds(Bounds(165.0, -47.0, 178.0, -34.0))))
        assertNull(TileWindow.find(index.copy(layer = layer.copy(id = "aerial")), ring))
        assertNull(index.cellAt(0, 0))
        assertEquals(cell, index.cellAt(1, 1)?.archive?.blob)
    }

    @Test fun onePixelMarginIncludesHeightSamplesAcrossAnEdge() {
        val near = AreaPlanner.bounds(Bounds(89.99998, -43.01, 89.99999, -43.0))
        val scope = assertNotNull(TileWindow.find(index, near))
        assertEquals(setOf(6143, 6144), scope.tiles.filter { it.z == 13 }.map { it.x }.toSet())
    }

    @Test fun hashReuseNoDataAndExistingArchivePlansAreDistinct() {
        val scope = TileWindow.find(index, ring)!!
        val heights = TileReceipt(TileLayer.TERRAIN, scope.release, scope.archives, scope.tiles.associateWith { if (it.z == 0) null else sample })
        val options = AreaQuotes.prepare(listOf(index), ring)
        assertEquals(3000L, options.select(setOf("elevation")).plan!!.totalBytes)
        val small = options.withTiles(listOf(heights)).select(setOf("elevation"))
        assertEquals(212L, small.plan!!.downloadBytes)
        assertEquals(212L, small.layers.single().bytes)
        assertEquals("nz2", heights.forWindow(scope.copy(release = "nz2"))?.release)
        assertNull(heights.forWindow(scope.copy(archives = setOf("d".repeat(64)))))
        val release = AreaRelease("f".repeat(64), byteArrayOf(1, 2))
        val manifest = HostedManifest.area("one", "r1", listOf(overview, sample), release = release, tiles = listOf(heights))
        val bytes = manifest.originalJson.encodeToByteArray()
        assertFails { HostedManifest.parse(bytes) }
        val parsed = HostedManifest.parseStored(bytes) { _, _ -> release }
        assertEquals(heights, parsed.tiles.single())
        assertEquals(1212L, parsed.totalUniqueBytes)
        assertEquals("/v1/r/nz1/t/elevation/1/1/1", parsed.components.last().objectRef.url)
        assertEquals(2, parsed.components.size)
        assertFails { HostedManifest.area("one", "r1", listOf(overview), release = release, tiles = listOf(heights)) }
    }

    @Test fun mixedOverviewAndDetailRangesRoundTripAndBindEverySliceToItsOwnParent() {
        val window = TileWindow.find(index, ring)!!
        val tiles = window.tiles.associateWith { sample }
        val ranges = window.tiles.associateWith { t -> TileSlice(if (t.z == 0) overview else cell, 127L) }
        val receipt = TileReceipt(window.layer, window.release, window.archives, tiles, ranges)
        assertTrue(receipt.matches(index))
        val release = AreaRelease("f".repeat(64), byteArrayOf(1, 2))
        val manifest = HostedManifest.area("one", "r1", receipt.blobs, release = release, tiles = listOf(receipt))
        assertTrue(manifest.originalJson.contains("\"areaVersion\":5"))
        val reparsed = HostedManifest.parseStored(manifest.originalJson.encodeToByteArray()) { _, _ -> release }
        assertEquals(receipt, reparsed.tiles.single())
        assertEquals(sample.bytes, reparsed.totalUniqueBytes)
        assertNotNull(reparsed.components.single().objectRef.slice)
        val first = window.tiles.first { it.z == 0 }
        assertFalse(receipt.copy(slices = ranges + (first to TileSlice(cell, 127))).matches(index))
        assertFails { receipt.copy(slices = ranges - first) }
        for (start in listOf(-1L,126L,overview.bytes-sample.bytes+1,Long.MAX_VALUE)) {
            assertFails { receipt.copy(slices = ranges + (first to TileSlice(overview, start))) }
        }
    }

    @Test fun overviewOnlyLeavesEveryRequiredDetailArchiveInThePlan() {
        val broad = AreaPlanner.bounds(Bounds(165.0, -47.0, 178.0, -34.0))
        val small = TileWindow.find(index, broad, overviewOnly = true)!!
        assertEquals(setOf(Tile(0,0,0)), small.tiles)
        val set = TileReceipt(small.layer, small.release, small.archives, small.tiles.associateWith { sample })
        val options = AreaQuotes.prepare(listOf(index), broad, installed = setOf(cell.sha256))
        val quote = options.withTiles(listOf(set)).select(setOf("elevation"))
        assertEquals(2212L, quote.plan!!.totalBytes)
        assertEquals(listOf(sample), quote.plan.missing)
        assertEquals(cell.bytes + sample.bytes, quote.layers.single().bytes)
        assertFalse(set.matches(index.copy(layer = layer.copy(release = "nz2"))))
        assertNull(set.forWindow(small.copy(layer = TileLayer.STREETS)))
    }

    @Test fun newReadersStillUnderstandTerrainOnlyReceipts() {
        val receipt = TileReceipt(TileLayer.TERRAIN, "nz1", setOf(overview.sha256), mapOf(Tile(0,0,0) to sample))
        val release = AreaRelease("f".repeat(64), byteArrayOf(1,2))
        val data = receipt.json().toString().replace("\"layer\":\"elevation\",", "")
        val old = """{"areaVersion":3,"snapshot":"${release.hash}","snapshotBytes":2,"packId":"one","revision":"nz1","elevation":$data,"objects":[]}"""
        val manifest = HostedManifest.parseStored(old.encodeToByteArray()) { _, _ -> release }
        assertEquals(listOf(receipt), manifest.tiles)
        assertEquals(sample.bytes, manifest.totalUniqueBytes)
        assertEquals("/v1/r/nz1/t/elevation/0/0/0", manifest.components.single().objectRef.url)
        val duplicate = """{"areaVersion":4,"snapshot":"${release.hash}","snapshotBytes":2,"packId":"one","revision":"nz1","tileSets":[${receipt.json()},${receipt.json()}],"objects":[]}"""
        assertFails { HostedManifest.parseStored(duplicate.encodeToByteArray()) { _, _ -> release } }
    }

    @Test fun onlyExactSameOriginTilePathsCanBeReferenced() {
        assertEquals(TileLayer.AERIAL, ObjectRef("/v1/r/r1/t/aerial/18/256445/162123", sample.sha256, sample.bytes).tileLayer)
        for (path in listOf("/v1/r/r1/t/elevation/1/1/2", "/v1/r/r1/t/osm/18/0/1", "/v1/r/r1/t/aerial/19/1/1", "/v1/r/r1/t/other/1/0/0", "/v1/r/r1/t/elevation/1/00/0",
            "/v1/r/r1/t/elevation/1/0/0?", "/v1/r/../t/elevation/1/0/0", "https://example.org/v1/r/r1/t/elevation/1/0/0")) {
            assertFails { ObjectRef(path, sample.sha256, sample.bytes) }
        }
        assertFails { TileReceipt(TileLayer.TERRAIN, "bad/path", setOf(overview.sha256), mapOf(Tile(1,0,0) to sample)) }
        assertFails { TileReceipt(TileLayer.TERRAIN, "one", setOf(overview.sha256),
            mapOf(Tile(1,0,0) to sample, Tile(1,0,1) to sample.copy(bytes = 1))) }
    }
}
