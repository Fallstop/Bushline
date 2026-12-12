package nz.bushline.app.tileapi

import nz.bushline.app.elevation.DemFixture
import nz.bushline.shared.tileapi.*
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TerrainEditionTest {
    private val live = DemFixture.index()
    private val at = Tile(13, DemFixture.LIDAR_X * 8, DemFixture.Y * 8)
    private val next = at.copy(x = at.x + 1)
    private val earlier = live.copy(layer = live.layer.copy(release = "earlier"))
    private val different = earlier.copy(cells = earlier.cells.map { cell ->
        cell.copy(archive = cell.archive.copy(blob = Blob("d".repeat(64), 123)))
    })

    private fun area(index: CellIndex, vararg tiles: Tile): ArchiveTiles.InstalledLayer {
        val b = Blob("0".repeat(64), 1)
        val receipt = TileReceipt(TileLayer.TERRAIN, index.layer.release,
            setOf(index.cells.first().archive.blob.sha256), tiles.associateWith { b })
        return ArchiveTiles.InstalledLayer(index, "2026-01-01T00:00:00Z", mapOf(b.sha256 to File("unused")), receipt)
    }

    @Test fun surveyInformationComesFromTheBestCoveredEdition() {
        val first = area(different, at)
        val second = area(different, next)
        val current = area(live, next)
        val route = listOf(at, next)
        assertSame(live, ArchiveTiles { listOf(current) }.profileIndex(live) { error("single edition") })
        assertSame(live, ArchiveTiles { listOf(first, current) }.profileIndex(live) { route })
        assertSame(different, ArchiveTiles { listOf(first, second, current) }.profileIndex(live) { route })
        assertSame(live, ArchiveTiles { listOf(first.copy(files = emptyMap())) }.profileIndex(live) { route })
        assertSame(live, ArchiveTiles { listOf(first) }.profileIndex(live) { listOf(next) })
    }

    @Test fun onlyTheSamePublishedCellCanStandInForAnotherEdition() {
        val root = Files.createTempDirectory("edition").toFile()
        var fallback = different
        val origin = "https://tiles.invalid"
        val client = tileHttpClient(root, origin,
            InstalledTiles { _, _, _ -> InstalledTile(byteArrayOf(1), "webp", "none", fallback) }, { false })
        fun request(profile: Boolean): Int {
            val builder = Request.Builder().url("$origin/v1/r/r1/t/elevation/13/${at.x}/${at.y}")
            if (profile) builder.tag(CellIndex::class.java, live)
            return client.newCall(builder.build()).execute().use { it.code }
        }
        try {
            assertEquals(200, request(false))
            assertEquals(TileInterceptor.OFFLINE_MISS, request(true))
            fallback = earlier
            assertEquals(200, request(true))
        } finally { client.cache?.close(); root.deleteRecursively() }
    }
}
