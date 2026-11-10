package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.panels.Formats
import nz.bushline.shared.geo.LatLon

/** A recorded walk's first name, from where it began; renaming it later works as for any walk. */
object WalkNames {
    /** Near a DOC hut or campsite, or on a DOC track; null when nothing named is close. */
    fun at(p: LatLon, doc: DocSnapshot?): String? {
        val near = doc?.near(p, 400.0, 20).orEmpty()
        near.firstOrNull { it.kind != DocKind.Track }?.let { return "Walk near ${it.name}" }
        near.firstOrNull { it.kind == DocKind.Track && it.distance < 150 }?.let { return "Walk on ${it.name}" }
        return null
    }

    fun dated(millis: Long): String = "Walk, ${Formats.day(millis)}"
}
