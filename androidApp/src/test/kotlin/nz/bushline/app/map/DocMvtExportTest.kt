package nz.bushline.app.map

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocFeatures
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import kotlin.math.*

/** Optional national fixture. Decode and check the output with web/scripts/check-doc-tiles.mjs. */
class DocMvtExportTest {
    @Test fun writeEveryOccupiedTile() {
        val path = System.getenv("TEST_DOC_MVT_DIR")
        assumeTrue(!path.isNullOrBlank())
        val root = File(checkNotNull(path))
        val tracks = File(root, "tracks.geojson")
        val huts = File(root, "huts.geojson")
        val camps = File(root, "campsites.geojson")
        val snapshot = DocSnapshot(
            DocFeatures.parseTracks(tracks.readBytes()), DocFeatures.parseHuts(huts.readBytes()),
            DocFeatures.parseCampsites(camps.readBytes()), tracks, huts, camps, "fixture", null, "DOC",
        )
        val grids = listOf("doc-tracks", "doc-huts", "doc-campsites").map { DocTileGrid(it, snapshot) }
        val points = listOf(
            snapshot.tracks.flatMap { it.parts }.flatten(),
            snapshot.huts.map { it.position },
            snapshot.campsites.map { it.position },
        )
        DataOutputStream(File(root, "samples.bin").outputStream().buffered()).use { out ->
            for (z in 8..14) for ((kind, grid) in grids.withIndex()) {
                val scale = (1 shl z).toDouble()
                val cells = points[kind].mapTo(LinkedHashSet()) { p ->
                    val x = floor((.5 + p.lon / 360) * scale).toInt()
                    val y = floor((.5 - asinh(tan(p.lat * PI / 180)) / (2 * PI)) * scale).toInt()
                    (x shl 16) or y
                }
                for (cell in cells) {
                    val x = cell ushr 16
                    val y = cell and 65535
                    val bytes = grid.tile(z, x, y)
                    out.writeInt(kind)
                    out.writeInt(z)
                    out.writeInt(x)
                    out.writeInt(y)
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
            }
        }
    }
}
