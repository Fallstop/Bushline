package nz.bushline.app.doc

import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.LineStops
import java.io.File

/**
 * DOC reference data that the map draws and the app opens, searches and plans over: the national
 * snapshot from Bushline's server.
 * The file handles name verified local copies, either raw GeoJSON or compressed blocks.
 */
data class DocSnapshot(
    val tracks: List<DocTrack>,
    val huts: List<DocHut>,
    /** Campsites share the hut shape: a named point with a DOC kind and characteristics. */
    val campsites: List<DocHut>,
    val tracksFile: File,
    val hutsFile: File,
    val campsitesFile: File?,
    /** The exact identity of this data. Followed track sections are keyed on it. */
    val revision: String,
    /** The date the data was taken from DOC (YYYY-MM-DD), if known. */
    val snapshotDate: String?,
    val attribution: String,
) {
    val stops by lazy { LineStops(huts + campsites, DocHut::position) }
}
