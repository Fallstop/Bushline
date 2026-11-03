package nz.bushline.app.map

import kotlinx.serialization.json.JsonPrimitive
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.geo.LatLon
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * The map draws slim copies of the DOC files: geometry, asset ID and name only. MapLibre copies every
 * feature property into each GeoJSON tile it cuts, and DOC's full records made the national tracks
 * cost about 370 MB of native heap on the emulator. Copies are written once per DOC revision.
 */
object DocMapFiles {
    const val TRACKS = "doc-tracks"
    const val HUTS = "doc-huts"
    const val CAMPSITES = "doc-campsites"

    /** Source ID to slim file; written to [root] if this revision has none yet. Call off the main thread. */
    fun prepare(doc: DocSnapshot, root: File): Map<String, File> {
        val dir = File(root, digest(doc.revision + "\n" + doc.tracksFile.absolutePath))
        val files = mapOf(TRACKS to File(dir, "tracks.geojson"), HUTS to File(dir, "huts.geojson"), CAMPSITES to File(dir, "campsites.geojson"))
        if (files.values.all { it.isFile }) return files
        root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
        dir.mkdirs()
        write(files.getValue(TRACKS), doc.tracks.map { t ->
            feature(t.assetId, t.name, """{"type":"MultiLineString","coordinates":[${t.parts.joinToString(",") { line(it) }}]}""")
        })
        write(files.getValue(HUTS), doc.huts.map(::point))
        write(files.getValue(CAMPSITES), doc.campsites.map(::point))
        return files
    }

    private fun point(p: DocHut) = feature(p.assetId, p.name, """{"type":"Point","coordinates":${coord(p.position)}}""")

    private fun feature(assetId: String, name: String, geometry: String) =
        """{"type":"Feature","properties":{"assetId":${JsonPrimitive(assetId)},"name":${JsonPrimitive(name)}},"geometry":$geometry}"""

    private fun line(points: List<LatLon>) = points.joinToString(",", "[", "]", transform = ::coord)
    private fun coord(p: LatLon) = String.format(Locale.ROOT, "[%.6f,%.6f]", p.lon, p.lat)

    /** Written aside and renamed, so a half-written file is never mistaken for a finished one. */
    private fun write(file: File, features: List<String>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.bufferedWriter().use { w ->
            w.write("""{"type":"FeatureCollection","features":[""")
            features.forEachIndexed { i, f -> if (i > 0) w.write(","); w.write(f) }
            w.write("]}")
        }
        check(tmp.renameTo(file)) { "Could not publish $file" }
    }

    private fun digest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
