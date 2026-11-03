package nz.bushline.app.map

import kotlinx.serialization.json.JsonPrimitive
import nz.bushline.app.doc.DocFilesRef
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.geo.LatLon
import java.io.File
import java.security.MessageDigest

/**
 * The map draws slim copies of the DOC files: geometry, asset ID and name only. MapLibre copies every
 * feature property into each GeoJSON tile it cuts: on the emulator the full national tracks file took
 * about 333 MB of native heap against 44 MB for its copy (docs/release-map.md). Written once per revision.
 */
object DocMapFiles {
    const val TRACKS = "doc-tracks"
    const val HUTS = "doc-huts"
    const val CAMPSITES = "doc-campsites"

    /**
     * Source ID to slim file; written to [root] if this revision has none yet. Call off the main thread.
     * Synchronized because a cancelled caller's write keeps running while a restarted one begins.
     */
    @Synchronized fun prepare(doc: DocSnapshot, root: File): Map<String, File> {
        val dir = dir(root, doc.revision, doc.tracksFile)
        val files = files(dir)
        // The marker is written last, so a copy interrupted by process death is rewritten, never trusted.
        val complete = File(dir, "complete")
        if (isComplete(dir, files)) return files
        root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
        dir.deleteRecursively()
        dir.mkdirs()
        write(files.getValue(TRACKS), doc.tracks.map { t ->
            feature(t.assetId, t.name, """{"type":"MultiLineString","coordinates":[${t.parts.joinToString(",") { line(it) }}]}""")
        })
        write(files.getValue(HUTS), doc.huts.map(::point))
        write(files.getValue(CAMPSITES), doc.campsites.map(::point))
        check(complete.createNewFile()) { "Could not mark $dir complete" }
        return files
    }

    /** The copies already written for these files, which the map can draw before the snapshot is parsed; null if there are none. */
    @Synchronized fun existing(ref: DocFilesRef, root: File): Map<String, File>? =
        dir(root, ref.revision, ref.tracksFile).let { dir -> files(dir).takeIf { isComplete(dir, it) } }

    /** Android may clear cache files one at a time, oldest first, so the marker can outlive the data it vouches for. */
    private fun isComplete(dir: File, files: Map<String, File>) = File(dir, "complete").isFile && files.values.all { it.isFile }

    private fun dir(root: File, revision: String, tracksFile: File) = File(root, digest(revision + "\n" + tracksFile.absolutePath))
    private fun files(dir: File) = mapOf(TRACKS to File(dir, "tracks.geojson"), HUTS to File(dir, "huts.geojson"), CAMPSITES to File(dir, "campsites.geojson"))

    private fun point(p: DocHut) = feature(p.assetId, p.name, """{"type":"Point","coordinates":${coord(p.position)}}""")

    private fun feature(assetId: String, name: String, geometry: String) =
        """{"type":"Feature","properties":{"assetId":${JsonPrimitive(assetId)},"name":${JsonPrimitive(name)}},"geometry":$geometry}"""

    private fun line(points: List<LatLon>) = points.joinToString(",", "[", "]", transform = ::coord)
    private fun coord(p: LatLon) = "[${micro(p.lon)},${micro(p.lat)}]"

    /** Six decimals (about 0.1 m) without String.format, which made writing the national copies take 1.7 s. */
    private fun micro(v: Double): String = (Math.round(v * 1e6) / 1e6).toString()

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
