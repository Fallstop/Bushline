package nz.bushline.app

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.map.MapBridge
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellViewModel
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.RenderingStats
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Opt in with -e bushlineMapPerformance true. Use identical probe source and host ABI keeps for comparisons.
 * Real Choreographer animations, production style/server, no Compose test clock and no cache clearing.
 * "First visit" means first in this run: the persistent HTTP cache may already contain these tiles.
 */
@RunWith(AndroidJUnit4::class)
class MapInteractionPerformanceTest {
    @Test fun liveLayersAndCamera() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineMapPerformance") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("map", android.content.Context.MODE_PRIVATE)
        val saved = listOf("camera", "basemap", "hillshade").associateWith { prefs.all[it] }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            await("map view") { RenderProbe.find(activity.window.decorView) != null }
            val map = ImageryProbe.map(activity)
            val graph = ImageryProbe.graph(activity)
            await("release style", 90_000) {
                graph.tiles.refreshDone.value && !MapBridge.restyling.value && map.style?.isFullyLoaded == true
            }
            check(graph.tiles.release.value != null) { "Live release required; configure the same origin for both APKs" }
            val release = graph.tiles.release.value!!
            if (release.release.datasets.any { it.id == "doc" }) {
                val revision = checkNotNull(release.datasets.firstOrNull { it.dataset.id == "doc" }) {
                    "Release declares DOC but its descriptor was not verified"
                }.dataset.revision
                await("current DOC snapshot", 120_000) { graph.doc.value?.revision == revision }
                awaitDocSources(activity, map, graph)
            }
            lateinit var vm: ShellViewModel
            ImageryProbe.onMain { vm = ViewModelProvider(activity)[ShellViewModel::class.java] }
            val original = vm.state.value
            val view = RenderProbe.find(activity.window.decorView)!!
            val sampler = FrameSampler(activity.window, view)
            try {
                Log.i(TAG, JSONObject().put("kind", "conditions").put("model", Build.MODEL)
                    .put("sdk", Build.VERSION.SDK_INT).put("debug", BuildConfig.DEBUG)
                    .put("release", graph.tiles.release.value!!.release.id)
                    .put("label", InstrumentationRegistry.getArguments().getString("bushlinePerfLabel", "unspecified"))
                    .put("refreshHz", activity.display?.refreshRate).put("cache", "retained; first visit is not cold")
                    .put("docReady", graph.doc.value != null).put("docChecked", graph.docChecked.value)
                    .put("docRevision", graph.doc.value?.revision)
                    .put("mapIdleMeaning", "native idle includes empty and missing tiles; not screenshot verification")
                    .put("input", "same ViewModel action as layers button; camera animations are programmatic")
                    .put("sheetWindowMs", 1800).put("warmupPairs", 1).put("measuredPairs", 4).toString())
                ImageryProbe.onMain { vm.update { it.copy(stack = listOf(Route.Home), detent = Detent.Peek, basemap = Basemap.Topo) } }
                SystemClock.sleep(1000)
                moveToIdle(view, map, -40.956, 173.052, 13.0, animated = false)
                repeat(2) {
                    ImageryProbe.onMain { vm.update { it.toggle(Route.Layers) } }
                    SystemClock.sleep(1800)
                }
                repeat(4) { n ->
                    listOf("open", "close").forEach { action ->
                        measure("layers-$action-$n", sampler, graph) {
                            ImageryProbe.onMain { vm.update { it.toggle(Route.Layers) } }
                            SystemClock.sleep(1800)
                        }
                    }
                }
                for (basemap in listOf(Basemap.Topo, Basemap.Aerial)) {
                    ImageryProbe.onMain { vm.update { it.copy(basemap = basemap) } }
                    SystemClock.sleep(700)
                    moveToIdle(view, map, -40.956, 173.052, 12.0, animated = false)
                    // Nearby views straddle several z17/z18 tiles. Existing disk cache is deliberately retained.
                    repeat(2) { pass ->
                        val visits = if (pass == 0) "first-visit" else "repeat"
                        val zooms = if (basemap == Basemap.Aerial) listOf(13.0, 16.0, 17.5) else listOf(13.0, 14.0, 15.0)
                        zooms.forEach { zoom ->
                            measure("${basemap.name}-$visits-z$zoom", sampler, graph) {
                                moveToIdle(view, map, -40.956, 173.052, zoom, animated = false)
                            }
                        }
                        listOf(173.062, 173.072, 173.052).forEachIndexed { i, lon ->
                            measure("${basemap.name}-$visits-pan$i", sampler, graph) {
                                moveToIdle(view, map, -40.956, lon, if (basemap == Basemap.Aerial) 17.5 else 15.0, animated = true)
                            }
                        }
                    }
                }
            } finally {
                sampler.close()
                ImageryProbe.onMain { vm.update { original } }
            }
        } finally {
            scenario.close()
            // Restore only preferences this probe changes; routes, walks, areas and caches are never removed.
            prefs.edit().apply {
                saved.forEach { (key, value) ->
                    when (value) { is String -> putString(key, value); is Boolean -> putBoolean(key, value); null -> remove(key) }
                }
            }.commit()
        }
    }

    private fun awaitDocSources(activity: MainActivity, map: org.maplibre.android.maps.MapLibreMap, graph: AppGraph) {
        val doc = checkNotNull(graph.doc.value)
        val ref = nz.bushline.app.doc.DocFilesRef(doc.revision, doc.tracksFile)
        val end = SystemClock.elapsedRealtime() + 120_000
        while (SystemClock.elapsedRealtime() < end) {
            // File verification takes the writer's lock: never block the UI thread on it.
            val files = nz.bushline.app.map.DocMapFiles.existing(ref, java.io.File(activity.cacheDir, "doc-map"))
            var applied = false
            if (files != null) ImageryProbe.onMain {
                val style = map.style
                applied = !MapBridge.restyling.value && style?.isFullyLoaded == true && files.all { (id, file) ->
                    style.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>(id)?.uri == "file://${file.absolutePath}"
                }
            }
            if (applied) return
            SystemClock.sleep(100)
        }
        error("Current DOC files were not applied to the map style")
    }

    private fun measure(label: String, sampler: FrameSampler, graph: AppGraph, work: () -> Unit) {
        val cache = graph.tiles.http.cache
        val beforeNetwork = cache?.networkCount() ?: 0
        val beforeHits = cache?.hitCount() ?: 0
        sampler.begin()
        val start = SystemClock.elapsedRealtime()
        work()
        val elapsed = SystemClock.elapsedRealtime() - start
        Log.i(TAG, sampler.end().put("kind", "phase").put("phase", label).put("elapsedMs", elapsed)
            .put("httpNetwork", (cache?.networkCount() ?: 0) - beforeNetwork)
            .put("httpCacheHits", (cache?.hitCount() ?: 0) - beforeHits).toString())
    }

    private fun moveToIdle(view: MapView, map: org.maplibre.android.maps.MapLibreMap,
        lat: Double, lon: Double, zoom: Double, animated: Boolean) {
        val idle = CountDownLatch(1)
        val listener = MapView.OnDidBecomeIdleListener { idle.countDown() }
        ImageryProbe.onMain {
            view.addOnDidBecomeIdleListener(listener)
            val update = CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), zoom)
            if (animated) map.animateCamera(update, 700) else map.moveCamera(update)
        }
        try { check(idle.await(45, TimeUnit.SECONDS)) { "Map did not become idle (including empty/missing tiles)" } }
        finally { ImageryProbe.onMain { view.removeOnDidBecomeIdleListener(listener) } }
    }

    private fun await(label: String, timeoutMs: Long = 30_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            var done = false
            ImageryProbe.onMain { done = ready() }
            if (done) return
            SystemClock.sleep(100)
        }
        error("Timed out waiting for $label")
    }

    companion object { const val TAG = "MapInteractionPerf" }
}

/** HWUI durations do not measure the map's SurfaceView; native encode/GPU durations are separate. */
private class FrameSampler(private val window: Window, private val view: MapView) : AutoCloseable {
    private val thread = HandlerThread("map-perf-frames").apply { start() }
    private val handler = Handler(thread.looper)
    private val ui = mutableListOf<Double>()
    private val uiMetrics = linkedMapOf(
        "unknownDelay" to FrameMetrics.UNKNOWN_DELAY_DURATION,
        "input" to FrameMetrics.INPUT_HANDLING_DURATION,
        "animation" to FrameMetrics.ANIMATION_DURATION,
        "layoutMeasure" to FrameMetrics.LAYOUT_MEASURE_DURATION,
        "draw" to FrameMetrics.DRAW_DURATION,
        "sync" to FrameMetrics.SYNC_DURATION,
        "commandIssue" to FrameMetrics.COMMAND_ISSUE_DURATION,
        "swapBuffers" to FrameMetrics.SWAP_BUFFERS_DURATION,
        "gpu" to FrameMetrics.GPU_DURATION,
    )
    private val uiBreakdown = uiMetrics.mapValues { mutableListOf<Double>() }
    private val encode = mutableListOf<Double>()
    private val gpu = mutableListOf<Double>()
    private var dropped = 0
    private var start = Long.MAX_VALUE
    private var end = Long.MAX_VALUE
    private val lock = Any()
    private val uiListener = Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
        synchronized(lock) {
            val timestamp = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
            if (timestamp in start..end) {
                ui += metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6
                uiMetrics.forEach { (name, metric) ->
                    val nanos = metrics.getMetric(metric)
                    if (nanos >= 0) uiBreakdown.getValue(name) += nanos / 1e6
                }
                dropped += lost
            }
        }
    }
    private val mapListener = object : MapView.OnDidFinishRenderingFrameWithStatsListener {
        override fun onDidFinishRenderingFrame(fully: Boolean, stats: RenderingStats) {
            synchronized(lock) {
                if (System.nanoTime() in start..end) {
                    encode += stats.encodingTime * 1000
                    gpu += stats.renderingTime * 1000
                }
            }
        }
    }

    init {
        ImageryProbe.onMain {
            window.addOnFrameMetricsAvailableListener(uiListener, handler)
            view.addOnDidFinishRenderingFrameListener(mapListener)
        }
    }

    fun begin() = synchronized(lock) {
        ui.clear(); encode.clear(); gpu.clear(); dropped = 0
        uiBreakdown.values.forEach { it.clear() }
        start = System.nanoTime(); end = Long.MAX_VALUE
    }

    fun end(): JSONObject {
        synchronized(lock) { end = System.nanoTime() }
        val drained = CountDownLatch(1)
        handler.post { drained.countDown() }
        check(drained.await(5, TimeUnit.SECONDS))
        return synchronized(lock) {
            JSONObject().put("hwuiMs", summary(ui)).put("mapEncodeMs", summary(encode))
                .put("mapGpuMs", summary(gpu)).put("droppedFrameMetricCallbacks", dropped)
                .put("hwuiBreakdownMs", JSONObject().apply {
                    uiBreakdown.forEach { (name, values) -> put(name, summary(values)) }
                })
        }
    }

    override fun close() {
        ImageryProbe.onMain {
            window.removeOnFrameMetricsAvailableListener(uiListener)
            view.removeOnDidFinishRenderingFrameListener(mapListener)
        }
        thread.quitSafely()
    }

    private fun summary(values: List<Double>): JSONObject {
        val sorted = values.sorted()
        fun p(q: Double): Double? = sorted.takeIf { it.isNotEmpty() }?.get(((sorted.size - 1) * q).toInt())
        return JSONObject().put("n", sorted.size).put("p50", p(.5)).put("p90", p(.9)).put("p99", p(.99))
            .put("max", sorted.lastOrNull()).put("over16_7ms", sorted.count { it > 16.7 })
    }
}
