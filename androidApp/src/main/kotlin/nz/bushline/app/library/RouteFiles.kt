package nz.bushline.app.library

import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.hex
import nz.bushline.app.download.sha256
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LibraryCodec
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RouteArchive
import nz.bushline.shared.plan.importedKeys
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One writer, the Library dispatcher. First publish any immutable geometry, then atomically replace
 * the small index, then reclaim unreferenced files. An interrupted migration leaves the old v1 JSON
 * readable. A rename, place edit or layer change never has to read or rewrite any large geometry.
 */
internal class RouteFiles(private val dir: File, private val disk: DurableFiles = DurableFiles()) {
    private val index = File(dir, "library.json")
    private val shapes = File(dir, "shapes")

    fun read(): LibraryFile {
        val library = if (index.isFile) LibraryCodec.decode(index.readText()) else LibraryFile()
        // No cleaning on a decode failure. The only remaining copy of a route may be in this folder.
        if (index.isFile) prune(library)
        return library
    }

    fun write(library: LibraryFile): LibraryFile {
        dir.mkdirs()
        val rows = library.routes.map { r ->
            if (r.archive != null || r.legs.sumOf { it.points.size } <= INLINE_POINTS) r else store(r)
        }
        val next = library.copy(schemaVersion = if (rows.any { it.archive != null }) 2 else 1, routes = rows)
        disk.write(index, LibraryCodec.encode(next).encodeToByteArray())
        prune(next)
        return next
    }

    private fun prune(library: LibraryFile) {
        val keep = library.routes.mapNotNullTo(hashSetOf()) { it.archive?.sha256 }
        shapes.listFiles()?.forEach { file ->
            if (file.name == TEMP || (file.extension == "gz" && file.nameWithoutExtension !in keep)) file.delete()
        }
    }

    /** Worker thread only. A missing or damaged file must not turn a preview into a new route. */
    fun open(entry: SavedRoute): SavedRoute {
        val ref = entry.archive ?: return entry
        val file = File(shapes, "${ref.sha256}.gz")
        if (file.length() != ref.bytes || sha256(file) != ref.sha256) throw IOException("Damaged route geometry")
        val legs = file.inputStream().use { raw ->
            GZIPInputStream(raw, BUFFER).buffered(BUFFER).use { input ->
                RouteGeometry.read(input)
            }
        }
        return entry.copy(legs = legs, archive = null)
    }

    private fun store(route: SavedRoute): SavedRoute {
        if (!shapes.isDirectory && !shapes.mkdirs()) throw IOException("Cannot create route storage")
        val temp = File(shapes, TEMP)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            temp.outputStream().use { file ->
                GZIPOutputStream(DigestOutputStream(file, digest), BUFFER).use { zipped ->
                    val output = zipped.buffered(BUFFER)
                    RouteGeometry.write(route.legs, output)
                    output.flush()
                    zipped.finish()
                    file.fd.sync()
                }
            }
            val key = hex(digest.digest())
            val target = File(shapes, "$key.gz")
            if (target.length() != temp.length() || sha256(target) != key) disk.move(temp, target)
            val box = requireNotNull(BoundingBox.around(route.legs.asSequence().flatMap { it.points }.map { it.latLon }.asIterable()))
            val ref = RouteArchive(key, target.length(), route.length, route.followedShare,
                listOf(box.west, box.south, box.east, box.north), overview(route.legs), route.legs.importedKeys())
            return route.copy(legs = emptyList(), archive = ref)
        } finally {
            temp.delete()
        }
    }

    /** At most one sample budget over the route, plus endpoints. Never connect an imported gap. */
    private fun overview(legs: List<Leg>): List<List<Pt>> {
        val stride = (legs.sumOf { it.points.size } + SAMPLES - 1) / SAMPLES
        return RoutePlanner.parts(legs).map { part ->
            buildList {
                var cursor = 0
                var last: Pt? = null
                for (leg in part) {
                    for (i in cursor until leg.points.size step stride) {
                        val p = leg.points[i]
                        add(Pt(p.lat, p.lon))
                    }
                    last = leg.points.lastOrNull() ?: last
                    cursor = (cursor - leg.points.size).mod(stride)
                }
                last?.let { p -> if (lastOrNull()?.let { it.lat != p.lat || it.lon != p.lon } != false) add(Pt(p.lat, p.lon)) }
            }
        }
    }

    private companion object {
        const val INLINE_POINTS = 512
        const val SAMPLES = 96
        const val BUFFER = 64 * 1024
        const val TEMP = "incoming"
    }
}
