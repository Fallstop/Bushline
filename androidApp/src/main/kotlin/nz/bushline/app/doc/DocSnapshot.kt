package nz.bushline.app.doc

import nz.bushline.app.pack.InstalledPack
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import java.io.File

/**
 * DOC reference data that the map draws and the app opens, searches and plans over. It comes from
 * the national snapshot on Bushline's server, or from the bundled Anchorage demo until that ships.
 * The GeoJSON files are verified local copies that MapLibre reads from disk.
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
    /** Bundled demonstration data, which must be labelled as demo data wherever it is shown. */
    val demo: Boolean,
) {
    companion object {
        fun demo(pack: InstalledPack) = DocSnapshot(
            tracks = pack.tracks, huts = pack.huts, campsites = emptyList(),
            tracksFile = pack.file("doc-tracks"), hutsFile = pack.file("doc-huts"), campsitesFile = null,
            revision = pack.manifest.revision, snapshotDate = null, attribution = "DOC", demo = true,
        )
    }
}
