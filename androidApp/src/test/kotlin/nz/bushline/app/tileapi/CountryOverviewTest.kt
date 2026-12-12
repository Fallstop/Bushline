package nz.bushline.app.tileapi

import nz.bushline.app.map.TestRelease
import nz.bushline.shared.tileapi.Archive
import nz.bushline.shared.tileapi.Blob
import nz.bushline.shared.tileapi.Tile
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CountryOverviewTest {
    @Test fun useThePackagedTilesOnlyForTheMatchingReleaseAndArchive() {
        val osm = TestRelease.NZ.indices.first { it.layer.id == "osm" }
        val archive = Archive(Blob(CountryOverview.ARCHIVE, 7_988_574), 0, 9)
        val matching = TestRelease.of(osm.copy(layer = osm.layer.copy(overview = archive)))
        val country = CountryOverview { File("src/main/assets", it).readBytes() }
        val tiles = listOf(Tile(3, 7, 4), Tile(3, 7, 5), Tile(4, 15, 9), Tile(4, 15, 10)) +
            (30..31).flatMap { x -> (19..20).map { y -> Tile(5, x, y) } }
        var total = 0
        for (tile in tiles) {
            val local = requireNotNull(country.resolve("r1", "osm", tile, matching))
            assertEquals("none", local.compression)
            assertEquals("mvt", local.format)
            total += requireNotNull(local.bytes).size
            assertNull(country.resolve("r2", "osm", tile, matching))
            assertNull(country.resolve("r1", "osm", tile, TestRelease.NZ))
            assertNull(country.resolve("r1", "osm", tile, null))
            assertNull(country.resolve("r1", "satellite", tile, matching))
        }
        assertEquals(62_203, total)
        assertNull(country.resolve("r1", "osm", Tile(3, 6, 5), matching))
        assertNull(country.resolve("r1", "osm", Tile(4, 15, 8), matching))
        assertNull(country.resolve("r1", "osm", Tile(6, 62, 40), matching))
    }
}
