package nz.bushline.app.doc

import nz.bushline.shared.doc.DocAlertFiles
import nz.bushline.shared.doc.DocGuideFiles
import nz.bushline.shared.doc.LiveAlerts
import nz.bushline.shared.doc.GuideAlerts
import nz.bushline.shared.doc.GuideEntry
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.LatLon
import java.io.File
import nz.bushline.app.tileapi.DatasetBlocks
import nz.bushline.app.tileapi.DatasetStore

/**
 * What DOC says about its huts, campsites and walks (docs/doc-guide.md), joined to the DOC snapshot by
 * feature id. Only an index is kept in memory; [entry] reads one feature from its verified file.
 */
class DocGuide(
    /** Where each feature's full record is: its file and its byte range there. */
    private val refs: Map<String, Pair<File, GuideRef>>,
    /** DOC walks with a start point; most also have a line ([GuideRef.bounds], [line]). */
    val walks: List<GuideRef>,
    private val alertsById: Map<String, GuideAlerts>,
    val revision: String,
    /** The day the guide was taken from DOC (YYYY-MM-DD), if known. */
    val snapshotDate: String?,
    val attribution: String,
    /**
     * When the alerts shown were last checked against DOC: the live copy's `checkedAt`, else the release's
     * `doc-alerts` source `acquiredAt`, else its newest `fetchedAt`, else the snapshot date (YYYY-MM-DD).
     */
    alertsAsOf: String? = null,
) {
    fun has(id: String): Boolean = id in refs

    fun ref(id: String): GuideRef? = refs[id]?.second

    fun alerts(id: String): GuideAlerts? = alertsById[id]

    val alertsAsOf: String? = alertsAsOf ?: alertsById.values.mapNotNull { it.fetchedAt }.maxOrNull() ?: snapshotDate

    /** This guide with [live] alerts in place of the release's, wholesale (live-alerts contract). */
    fun withLive(live: LiveAlerts): DocGuide =
        DocGuide(refs, walks, live.byId, revision, snapshotDate, attribution, live.checkedAt).also { it.lines = lines }

    /** The full record for [id], or null without one. Reads the phone's storage: call off the main thread. */
    fun entry(id: String): GuideEntry? = bytes(id)?.let(DocGuideFiles::entry)

    private var lines: LinkedHashMap<String, List<List<LatLon>>> = object : LinkedHashMap<String, List<List<LatLon>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<List<LatLon>>>) = size > 24
    }

    /** A walk's line, empty when the guide has only its point. Reads the phone's storage: call off the main thread. */
    fun line(id: String): List<List<LatLon>> {
        if (refs[id]?.second?.bounds == null) return emptyList()
        synchronized(lines) { lines[id]?.let { return it } }
        // A release can be replaced between opening the page and reading its shape.
        // Never cache an I/O failure as a walk without a line.
        val line = try {
            bytes(id)?.let(DocGuideFiles::line).orEmpty()
        } catch (_: java.io.IOException) {
            return emptyList()
        }
        synchronized(lines) { lines[id] = line }
        return line
    }

    private fun bytes(id: String): ByteArray? {
        val (file, ref) = refs[id] ?: return null
        return DatasetBlocks.read(file, ref.start, ref.end)
    }

    companion object {
        /** The guide's point files; walks are optional so a guide of huts alone still loads. */
        val POINT_FILES = listOf("huts", "campsites", "walks")

        fun read(files: Map<String, File>, alerts: File?, revision: String, snapshotDate: String?, attribution: String,
                 alertsAcquiredAt: String? = null, cache: DatasetStore.Index? = null): DocGuide {
            val refs = HashMap<String, Pair<File, GuideRef>>()
            var walks = emptyList<GuideRef>()
            val groups = DocIndex.guide(cache, revision) {
                files.filterKeys { it in POINT_FILES }.mapValues { DocGuideFiles.index(DatasetBlocks.read(it.value)) }
            }
            for (name in POINT_FILES) {
                val file = files[name] ?: continue
                val index = groups.getValue(name)
                index.forEach { refs[it.id] = file to it }
                if (name == "walks") walks = index.filter { it.at != null }
            }
            return DocGuide(refs, walks, alerts?.let { DocAlertFiles.release(DatasetBlocks.read(it)) }.orEmpty(), revision, snapshotDate, attribution,
                alertsAcquiredAt)
        }
    }
}
