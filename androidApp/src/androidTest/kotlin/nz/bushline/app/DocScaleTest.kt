package nz.bushline.app

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.DocMapFiles
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Measurement only: national DOC files copied into the app's files/doc-national/ (run-as) are
 * parsed as DocRepository parses them, then drawn by MapLibre as full records and as the slim copies
 * the map uses. Results go to logcat under DocScale; skipped when the files are absent.
 */
@RunWith(AndroidJUnit4::class)
class DocScaleTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun measureNationalDoc() {
        val dir = File(rule.activity.filesDir, "doc-national")
        val tracks = File(dir, "doc-tracks.geojson"); val huts = File(dir, "doc-huts.geojson"); val camps = File(dir, "doc-campsites.geojson")
        assumeTrue("no national DOC files pushed", tracks.isFile && huts.isFile && camps.isFile)
        rule.waitUntil(30_000) { RenderProbe.find(rule.activity.window.decorView) != null }
        val map = ImageryProbe.map(rule.activity)
        rule.waitUntil(30_000) { var loaded = false; ImageryProbe.onMain { loaded = map.style?.isFullyLoaded == true }; loaded }
        repeat(3) { run ->
            val heap = javaHeap()
            val t0 = SystemClock.elapsedRealtimeNanos()
            val doc = DocSnapshot(DocFeatures.parseTracks(tracks.readText()), DocFeatures.parseHuts(huts.readText()),
                DocFeatures.parseCampsites(camps.readText()), tracks, huts, camps, "scale", null, "DOC", demo = false)
            val parseMs = ms(t0)
            val heapMb = (javaHeap() - heap) / 1e6
            val t1 = SystemClock.elapsedRealtimeNanos()
            val slim = DocMapFiles.prepare(doc, File(rule.activity.cacheDir, "doc-scale-$run"))
            Log.i(TAG, "run $run parse ${doc.tracks.size} tracks/${doc.huts.size} huts/${doc.campsites.size} campsites " +
                "in %.0f ms, Java heap +%.1f MB retained; slim copies %.0f ms, tracks %d bytes".format(parseMs, heapMb, ms(t1), slim.getValue(DocMapFiles.TRACKS).length()))
            draw(map, "slim", slim.getValue(DocMapFiles.TRACKS))
            draw(map, "full", tracks)
            File(rule.activity.cacheDir, "doc-scale-$run").deleteRecursively()
        }
    }

    /** Ten waypoints along the longest single-part track: every leg routed in full, then a point added. */
    @Test fun measurePlanning() {
        val dir = File(rule.activity.filesDir, "doc-national")
        val tracks = File(dir, "doc-tracks.geojson")
        assumeTrue("no national DOC files pushed", tracks.isFile)
        val doc = DocSnapshot(DocFeatures.parseTracks(tracks.readText()), emptyList(), emptyList(), tracks, tracks, null, "plan", null, "DOC", demo = false)
        val t0 = SystemClock.elapsedRealtimeNanos()
        val graph = PlanMath.graph(doc)!!
        val graphMs = ms(t0)
        val part = doc.tracks.filter { it.parts.size == 1 }.maxBy { it.parts[0].size }.parts[0]
        repeat(3) { run ->
            // Shifted each run, so every run routes legs the cache has not seen.
            val points = (0 until 10).map { part[(it * (part.size - 1) / 9 + run).coerceAtMost(part.size - 1)] }
            val plan = PlanDraft(points = points)
            val a = SystemClock.elapsedRealtimeNanos()
            val old = points.zipWithNext().map { (p, q) -> RoutePlanner.leg(p, q, graph) }
            val oldMs = ms(a)
            val b = SystemClock.elapsedRealtimeNanos()
            val fresh = PlanLegs.legs(plan, graph)
            val newMs = ms(b)
            val c = SystemClock.elapsedRealtimeNanos()
            PlanLegs.legs(plan.copy(points = points + part[part.size / 3]), graph)
            val addMs = ms(c)
            val d = SystemClock.elapsedRealtimeNanos()
            RoutePlanner.snap(points[3], graph.lines)
            val snapAll = ms(d)
            val e = SystemClock.elapsedRealtimeNanos()
            RoutePlanner.snap(points[3], PlanLegs.candidates(graph, points[3]))
            val snapNear = ms(e)
            check(old.map { it.mode } == fresh.map { it.mode }) { "prefiltered legs differ" }
            Log.i(TAG, "plan run $run (graph %.0f ms, ${part.size}-vertex track): 9 legs full %.0f ms, prefiltered cold %.0f ms, +1 point %.1f ms; snap all %.1f ms, near %.2f ms; ${fresh.count { it.mode == LegMode.FOLLOWS_LINE }} follow"
                .format(graphMs, oldMs, newMs, addMs, snapAll, snapNear))
        }
    }

    /** Time from setStyle to the map being idle at national and park zooms, and native heap at the end. */
    private fun draw(map: org.maplibre.android.maps.MapLibreMap, what: String, file: File) {
        ImageryProbe.onMain { map.setStyle(Style.Builder().fromJson("""{"version":8,"sources":{},"layers":[]}""")) }
        Thread.sleep(1500)
        val before = Debug.getNativeHeapAllocatedSize()
        val style = """{"version":8,"sources":{"t":{"type":"geojson","maxzoom":14,"data":"${AlidadeStyle.fileUrl(file)}"}},
            "layers":[{"id":"bg","type":"background","paint":{"background-color":"#ffffff"}},{"id":"t","type":"line","source":"t"}]}"""
        val t0 = SystemClock.elapsedRealtimeNanos()
        idle { ImageryProbe.onMain { map.setStyle(Style.Builder().fromJson(style)) } }
        val load = ms(t0)
        val t1 = SystemClock.elapsedRealtimeNanos()
        ImageryProbe.move(rule.activity, map, -41.3, 172.5, 5.5)
        val national = ms(t1)
        val t2 = SystemClock.elapsedRealtimeNanos()
        ImageryProbe.move(rule.activity, map, -39.2, 175.6, 10.0)
        val park = ms(t2)
        Log.i(TAG, "$what %d bytes: style to idle %.0f ms, z5.5 %.0f ms, z10 %.0f ms, native heap +%.1f MB".format(
            file.length(), load, national, park, (Debug.getNativeHeapAllocatedSize() - before) / 1e6))
    }

    private fun idle(action: () -> Unit) {
        val view = RenderProbe.find(rule.activity.window.decorView)!!
        val latch = CountDownLatch(1)
        val listener = MapView.OnDidBecomeIdleListener { latch.countDown() }
        ImageryProbe.onMain { view.addOnDidBecomeIdleListener(listener) }
        action()
        check(latch.await(60, TimeUnit.SECONDS)) { "map never became idle" }
        ImageryProbe.onMain { view.removeOnDidBecomeIdleListener(listener) }
    }

    private fun javaHeap(): Long { Runtime.getRuntime().gc(); Thread.sleep(200); return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } }
    private fun ms(t0: Long) = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6

    companion object { const val TAG = "DocScale" }
}
