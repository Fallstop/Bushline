package nz.bushline.app

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.download.sha256
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.DocMapFiles
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.tileapi.Dataset
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Compare full and slim GeoJSON and replay a route over the national dataset.
 * The test APK can carry the same release objects as ReferencePerformanceTest.
 * Legacy debug runs can still use files/doc-national in the target application.
 */
@RunWith(AndroidJUnit4::class)
class DocScaleTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val scratch = lazy { Files.createTempDirectory(rule.activity.cacheDir.toPath(), "doc-replay").toFile() }

    @After fun removeReplay() {
        if (scratch.isInitialized()) scratch.value.deleteRecursively()
    }

    private fun national(vararg names: String): List<File> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        if (assets.list("reference")?.contains("doc.json") != true) {
            val files = names.map { File(rule.activity.filesDir, "doc-national/doc-$it.geojson") }
            assumeTrue("no national DOC fixture", files.all { it.isFile })
            return files
        }
        val bytes = assets.open("reference/doc.json").use { it.readBytes() }
        val doc = Dataset.parse(bytes, "doc", sha256(bytes))
        return names.map { name ->
            val part = doc.files.single { it.id == name }
            val file = File(scratch.value, "doc-$name.geojson")
            GZIPInputStream(assets.open("reference/${part.blob.sha256}")).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            check(file.length() == part.content.bytes && sha256(file) == part.content.sha256)
            file
        }
    }

    @Test fun measureNationalDoc() {
        val (tracks, huts, camps) = national("tracks", "huts", "campsites")
        val map = ImageryProbe.settledMap(rule, rule.activity)
        rule.waitUntil(30_000) { var loaded = false; ImageryProbe.onMain { loaded = map.style?.isFullyLoaded == true }; loaded }
        repeat(3) { run ->
            val heap = javaHeap()
            val t0 = SystemClock.elapsedRealtimeNanos()
            val doc = DocSnapshot(DocFeatures.parseTracks(tracks.readText()), DocFeatures.parseHuts(huts.readText()),
                DocFeatures.parseCampsites(camps.readText()), tracks, huts, camps, "scale", null, "DOC")
            val parseMs = ms(t0)
            val heapMb = (javaHeap() - heap) / 1e6
            val t1 = SystemClock.elapsedRealtimeNanos()
            val slim = DocMapFiles.prepare(doc, File(scratch.value, "doc-scale-$run"))
            Log.i(TAG, "run $run parse ${doc.tracks.size} tracks/${doc.huts.size} huts/${doc.campsites.size} campsites " +
                "in %.0f ms, Java heap +%.1f MB retained; slim copies %.0f ms, tracks %d bytes".format(parseMs, heapMb, ms(t1), slim.getValue(DocMapFiles.TRACKS).length()))
            draw(map, "slim", slim.getValue(DocMapFiles.TRACKS))
            draw(map, "full", tracks)
            File(scratch.value, "doc-scale-$run").deleteRecursively()
        }
    }

    /** Ten waypoints along the longest single-part track: every leg routed in full, then a point added. */
    @Test fun measurePlanning() {
        val tracks = national("tracks").single()
        val doc = DocSnapshot(DocFeatures.parseTracks(tracks.readText()), emptyList(), emptyList(), tracks, tracks, null, "plan", null, "DOC")
        val t0 = SystemClock.elapsedRealtimeNanos()
        val graph = PlanMath.graph(doc)!!
        val graphMs = ms(t0)
        val router = PlanLegs(graph = graph)
        val part = doc.tracks.filter { it.parts.size == 1 }.maxBy { it.parts[0].size }.parts[0]
        repeat(3) { run ->
            // Shifted each run, so every run routes legs the cache has not seen.
            val points = (0 until 10).map { part[(it * (part.size - 1) / 9 + run).coerceAtMost(part.size - 1)] }
            val plan = PlanDraft(points = points)
            val a = SystemClock.elapsedRealtimeNanos()
            val old = points.zipWithNext().map { (p, q) -> RoutePlanner.leg(p, q, graph) }
            val oldMs = ms(a)
            val b = SystemClock.elapsedRealtimeNanos()
            val fresh = router.legs(plan)
            val newMs = ms(b)
            val c = SystemClock.elapsedRealtimeNanos()
            router.legs(plan.copy(points = points + part[part.size / 3]))
            val addMs = ms(c)
            val d = SystemClock.elapsedRealtimeNanos()
            RoutePlanner.snap(points[3], graph.lines)
            val snapAll = ms(d)
            val e = SystemClock.elapsedRealtimeNanos()
            RoutePlanner.snap(points[3], router.candidates(points[3]))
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
