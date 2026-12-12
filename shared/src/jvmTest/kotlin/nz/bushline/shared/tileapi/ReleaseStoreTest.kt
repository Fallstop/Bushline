package nz.bushline.shared.tileapi

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Cross-check a real tile-server store, including its datasets, with the app's parsers before publishing it.
 * Opt-in: BUSHLINE_RELEASE_STORE=<data dir>; BUSHLINE_RELEASE=<id> checks a staged release instead of current.json.
 */
class ReleaseStoreTest {
    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val buf = ByteArray(1 shl 20); while (true) { val n = s.read(buf); if (n < 0) break; d.update(buf, 0, n) } }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Quick metadata-only check. A leading space forces the general JSON path. */
    @Test fun publishedCellIndicesAgreeWithGeneralReader() {
        val root = File(System.getenv("BUSHLINE_RELEASE_STORE") ?: return)
        val release = Release.parse(File(root, "current.json").readBytes())
        for (ref in release.layers) {
            val dir = File(root, "releases/${release.id}/layers")
            val layer = Layer.parse(File(dir, "${ref.id}.json").readBytes(), release.id, ref.id)
            val bytes = File(dir, "${ref.id}/cells.json").readBytes()
            val cells = CellIndex.parse(bytes, layer)
            assertEquals(cells, CellIndex.parse(byteArrayOf(32) + bytes, layer))
            println("${ref.id} ${cells.cells.size} cells, compact reader ${PublishedCells(bytes).read(layer) != null}")
        }
    }

    @Test fun storeParsesWithTheClientRules() {
        val root = File(System.getenv("BUSHLINE_RELEASE_STORE") ?: return)
        val pointer = System.getenv("BUSHLINE_RELEASE")?.let { File(root, "releases/$it/release.json") } ?: File(root, "current.json")
        val release = Release.parse(pointer.readBytes())
        val objects = mutableSetOf<Blob>()
        for (ref in release.layers) {
            val layerBytes = File(root, "releases/${release.id}/layers/${ref.id}.json").readBytes()
            assertEquals(ref.json.blob, Blob(sha(layerBytes), layerBytes.size.toLong()), "${ref.id} layer JSON")
            val layer = Layer.parse(layerBytes, release.id, ref.id)
            val indexBytes = File(root, "releases/${release.id}/layers/${ref.id}/cells.json").readBytes()
            assertEquals(layer.index.blob, Blob(sha(indexBytes), indexBytes.size.toLong()), "${ref.id} cell index")
            val index = CellIndex.parse(indexBytes, layer)
            layer.overview?.let { objects += it.blob }
            index.cells.forEach { objects += it.archive.blob }
            println("${ref.id}: ${index.cells.size} cells, z${layer.minZoom}-${layer.maxZoom}, sources ${layer.sourceIds}")
        }
        for (blob in objects) {
            val f = File(root, "objects/${blob.sha256}.pmtiles")
            assertTrue(f.isFile, "missing object ${blob.sha256}")
            assertEquals(blob.bytes, f.length(), "object ${blob.sha256} size")
            assertEquals(blob.sha256, sha(f), "object ${blob.sha256} content")
        }
        for (ref in release.datasets) {
            val bytes = File(root, "releases/${release.id}/datasets/${ref.id}.json").readBytes()
            assertEquals(ref.json.blob, Blob(sha(bytes), bytes.size.toLong()), "${ref.id} dataset descriptor")
            val dataset = Dataset.parse(bytes, ref.id, sha(bytes))
            for (file in dataset.files) {
                val f = File(root, "dataset-objects/${file.blob.sha256}.geojson.gz")
                assertEquals(file.blob, Blob(sha(f), f.length()), "${ref.id}/${file.id} object")
                val content = java.util.zip.GZIPInputStream(f.inputStream()).use { it.readBytes() }
                assertEquals(file.content, Blob(sha(content), content.size.toLong()), "${ref.id}/${file.id} content")
            }
            println("${ref.id} ${dataset.snapshotDate}: ${dataset.files.joinToString { "${it.id} ${it.features}" }}")
        }
        println("${release.id}: ${release.layers.size} layers, ${objects.size} objects, ${release.datasets.size} datasets verified")
    }
}
