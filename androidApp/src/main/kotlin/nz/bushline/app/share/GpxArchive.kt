package nz.bushline.app.share

import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Freeze the selected index rows, not their archived shapes. Each document can
 * be opened independently even when the library exceeds one GPX's point limit.
 * Flat, numbered names allow duplicate titles and multi-select after extraction.
 */
internal data class GpxArchive(
    val routes: List<SavedRoute> = emptyList(),
    val walks: List<RecordingSummary> = emptyList(),
    val places: List<SavedPlace> = emptyList(),
) {
    val fileCount = routes.size + walks.size + (places.size + PLACES - 1) / PLACES

    /** Takes ownership of the destination. At most one walk or route is open at a time. */
    fun write(
        destination: OutputStream,
        openRoute: (SavedRoute) -> SavedRoute,
        openWalk: (RecordingSummary) -> RecordingSummary,
        progress: (Int) -> Unit = {},
    ) {
        ZipOutputStream(destination.buffered(64 * 1024)).use { zip ->
            require(fileCount > 0 && walks.all { it.fixCount > 0 })
            val text = zip.writer().buffered(32 * 1024)
            var done = 0
            fun document(kind: String, i: Int, name: String, emit: () -> Unit) {
                progress(done)
                val title = name.filter { it.isLetterOrDigit() || it in " _-" }.trim().take(60)
                val suffix = if (title.isBlank()) "" else "-$title"
                zip.putNextEntry(ZipEntry("$kind-${(i + 1).toString().padStart(3, '0')}$suffix.gpx"))
                emit()
                text.flush()
                zip.closeEntry()
                done++
            }
            routes.forEachIndexed { i, route ->
                document("Route", i, route.name) { Exchange.writeRoute(openRoute(route), text) }
            }
            walks.forEachIndexed { i, walk ->
                document("Walk", i, walk.title) { Exchange.writeRecording(openWalk(walk), text) }
            }
            for (start in places.indices step PLACES) {
                document("Places", start / PLACES, "") {
                    Exchange.writePlaces("Bushline places", places.subList(start, minOf(start + PLACES, places.size)), text)
                }
            }
            progress(done)
        }
    }

    // Allow long, XML-escaped notes without nearing the 25 MiB importer limit.
    private companion object { const val PLACES = 500 }
}
