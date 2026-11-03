package nz.bushline.app.doc

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import nz.bushline.shared.doc.DocFeatures
import java.io.File

/**
 * Debug builds only: DOC GeoJSON side-loaded into no_backup/doc-debug (tracks.geojson, huts.geojson,
 * campsites.geojson) replaces the bundled demo, to measure national scale before the verified
 * snapshot ships. It is unverified, so it is labelled as demo data.
 */
object DebugDoc {
    fun load(root: File): DocSnapshot? {
        val dir = File(root, "doc-debug")
        val tracks = File(dir, "tracks.geojson").takeIf { it.isFile } ?: return null
        val huts = File(dir, "huts.geojson").takeIf { it.isFile }
        val campsites = File(dir, "campsites.geojson").takeIf { it.isFile }
        val rt = Runtime.getRuntime()
        System.gc()
        val heapBefore = rt.totalMemory() - rt.freeMemory()
        val started = SystemClock.elapsedRealtimeNanos()
        val snapshot = DocSnapshot(
            tracks = DocFeatures.parseTracks(tracks.readText()),
            huts = huts?.let { DocFeatures.parseHuts(it.readText()) }.orEmpty(),
            campsites = campsites?.let { DocFeatures.parseHuts(it.readText()) }.orEmpty(),
            tracksFile = tracks, hutsFile = huts ?: File(dir, "none"), campsitesFile = campsites,
            revision = "debug-" + tracks.length() + "-" + tracks.lastModified(), snapshotDate = null, attribution = "DOC", demo = true,
        )
        val ms = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
        System.gc()
        val heapAfter = rt.totalMemory() - rt.freeMemory()
        Log.i("DebugDoc", "Parsed %d tracks (%d vertices), %d huts, %d campsites from %d bytes in %.0f ms; Java heap +%.1f MB (native %.1f MB)".format(
            snapshot.tracks.size, snapshot.tracks.sumOf { t -> t.parts.sumOf { it.size } }, snapshot.huts.size, snapshot.campsites.size,
            tracks.length() + (huts?.length() ?: 0) + (campsites?.length() ?: 0), ms, (heapAfter - heapBefore) / 1e6, Debug.getNativeHeapAllocatedSize() / 1e6))
        return snapshot
    }
}
