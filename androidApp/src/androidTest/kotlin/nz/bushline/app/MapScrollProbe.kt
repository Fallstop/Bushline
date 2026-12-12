package nz.bushline.app

import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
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
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.RenderingStats
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Fast, constant-speed pans across the live map, for comparing builds and settings on one device.
 * Opt in with `-e bushlineScroll true`. Optional: `-e scrollBasemaps Topo,Aerial,Vector`,
 * `-e scrollScreensPerSecond 2`, `-e scrollLabel text`, and the experiment switches read in [experiment].
 *
 * Each basemap runs the same out-and-back route twice. The first pass may fetch tiles; the second
 * finds them in memory or on disk. Reported per pass: the map's own frame intervals and render-thread
 * times, draw calls, how late the main thread ran its frame callbacks, and how long the map took to
 * settle afterwards. Frame intervals are stamped where MapLibre reports a finished frame on the main
 * thread, so they include main-thread delay; `dumpsys SurfaceFlinger --latency` gives presented frames.
 */
@RunWith(AndroidJUnit4::class)
class MapScrollProbe {
    private val args = InstrumentationRegistry.getArguments()

    @Test fun fastPans() {
        assumeTrue(args.getString("bushlineScroll") == "true")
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
            val release = checkNotNull(graph.tiles.release.value) { "A live release is required" }
            lateinit var vm: ShellViewModel
            ImageryProbe.onMain { vm = ViewModelProvider(activity)[ShellViewModel::class.java] }
            val original = vm.state.value
            val view = RenderProbe.find(activity.window.decorView)!!
            val speed = args.getString("scrollScreensPerSecond")?.toDouble() ?: 2.0
            val basemaps = (args.getString("scrollBasemaps") ?: "Topo,Aerial").split(',').map { Basemap.valueOf(it.trim()) }
            Log.i(TAG, JSONObject().put("kind", "conditions").put("model", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
                .put("debug", BuildConfig.DEBUG).put("release", release.release.id).put("refreshHz", activity.display?.refreshRate)
                .put("label", args.getString("scrollLabel", "unspecified")).put("screensPerSecond", speed)
                .put("experiments", JSONObject(EXPERIMENTS.associateWith { args.getString(it) }.filterValues { it != null })).toString())
            try {
                for (basemap in basemaps) {
                    ImageryProbe.onMain { vm.update { it.copy(stack = listOf(Route.Home), detent = Detent.Peek, basemap = basemap) } }
                    SystemClock.sleep(800)
                    await("style after basemap") { !MapBridge.restyling.value && map.style?.isFullyLoaded == true }
                    ImageryProbe.onMain { experiment(map, vm) }
                    val zoom = args.getString("scrollZoom")?.toDouble() ?: if (basemap == Basemap.Aerial) 16.0 else 14.0
                    moveToIdle(view, map, START_LAT, START_LON, zoom)
                    repeat(2) { pass ->
                        val sampler = Sampler(view)
                        val http = graph.tiles.http.cache
                        val network = http?.networkCount() ?: 0
                        val hits = http?.hitCount() ?: 0
                        sampler.begin()
                        // Out along a diagonal and back, so both passes cover the same ground.
                        val settle = route(sampler, map, speed, LEG_SECONDS)
                        val stats = sampler.end()
                        Log.i(TAG, stats.put("kind", "pass").put("basemap", basemap.name).put("pass", if (pass == 0) "first" else "repeat")
                            .put("zoom", zoom).put("settleMs", settle)
                            .put("httpNetwork", (http?.networkCount() ?: 0) - network).put("httpCacheHits", (http?.hitCount() ?: 0) - hits).toString())
                    }
                }
            } finally { ImageryProbe.onMain { vm.update { original } } }
        } finally {
            scenario.close()
            prefs.edit().apply {
                saved.forEach { (key, value) ->
                    when (value) { is String -> putString(key, value); is Boolean -> putBoolean(key, value); null -> remove(key) }
                }
            }.commit()
        }
    }

    /** Runtime stand-ins for changes not yet made in the app, so one APK measures both sides. */
    private fun experiment(map: MapLibreMap, vm: ShellViewModel) {
        val style = map.style ?: return
        args.getString("scrollHide")?.split(',')?.forEach { prefix ->
            style.layers.filter { it.id.startsWith(prefix.trim()) }.forEach { it.setProperties(PropertyFactory.visibility(Property.NONE)) }
        }
        args.getString("scrollHillshade")?.let { on -> vm.update { it.copy(overlays = it.overlays.copy(hillshade = on.toBoolean())) } }
        args.getString("scrollPrefetchDelta")?.let { map.setPrefetchZoomDelta(it.toInt()) }
    }

    /** Returns how long the map took to finish drawing every tile after the camera stopped. */
    private fun route(sampler: Sampler, map: MapLibreMap, screensPerSecond: Double, legSeconds: Int): Long {
        var widthDeg = 0.0; var heightDeg = 0.0
        lateinit var start: LatLng
        ImageryProbe.onMain {
            val b = map.projection.visibleRegion.latLngBounds
            widthDeg = b.longitudeSpan; heightDeg = b.latitudeSpan
            start = map.cameraPosition.target!!
        }
        val screens = screensPerSecond * legSeconds / Math.sqrt(2.0)
        val far = LatLng(start.latitude - heightDeg * screens * 0.5, start.longitude + widthDeg * screens)
        for (target in listOf(far, start)) {
            val done = CountDownLatch(1)
            ImageryProbe.onMain {
                map.easeCamera(CameraUpdateFactory.newLatLng(target), legSeconds * 1000, false, object : MapLibreMap.CancelableCallback {
                    override fun onCancel() = done.countDown()
                    override fun onFinish() = done.countDown()
                })
            }
            check(done.await(legSeconds + 20L, TimeUnit.SECONDS)) { "Camera leg did not finish" }
        }
        return sampler.settle()
    }

    private fun moveToIdle(view: MapView, map: MapLibreMap, lat: Double, lon: Double, zoom: Double) {
        val sampler = Sampler(view)
        sampler.begin()
        ImageryProbe.onMain { map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), zoom)) }
        if (sampler.settle(10_000) >= 10_000) Log.i(TAG, JSONObject().put("kind", "notSettled").put("pending", sampler.pending().toString()).toString())
        sampler.end()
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

    companion object {
        const val TAG = "MapScrollProbe"
        const val START_LAT = -40.956
        const val START_LON = 173.052
        const val LEG_SECONDS = 6
        val EXPERIMENTS = listOf("scrollHide", "scrollHillshade", "scrollPrefetchDelta", "scrollZoom")
    }
}

/** Collects the map's frames and the main thread's frame callbacks between [begin] and [end]. */
private class Sampler(private val view: MapView) {
    private val frameAt = ArrayList<Long>(4096)
    private val encode = ArrayList<Double>(4096)
    private val gpu = ArrayList<Double>(4096)
    private val draws = ArrayList<Double>(4096)
    private val late = ArrayList<Double>(4096)
    private var running = false
    @Volatile private var lastFrame = 0L
    @Volatile private var complete = false
    private val mapListener = object : MapView.OnDidFinishRenderingFrameWithStatsListener {
        override fun onDidFinishRenderingFrame(fully: Boolean, stats: RenderingStats) {
            if (!running) return
            lastFrame = SystemClock.elapsedRealtime(); complete = fully
            frameAt += System.nanoTime(); encode += stats.encodingTime * 1000; gpu += stats.renderingTime * 1000
            draws += stats.numDrawCalls.toDouble(); uploads += stats.textureUpdateBytes / 1024.0
        }
    }
    private val uploads = ArrayList<Double>(4096)
    private val requested = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val tileMs = java.util.concurrent.ConcurrentHashMap<String, MutableList<Double>>()
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Int>()
    // Tile actions arrive on MapLibre's own threads.
    private val tileListener = MapView.OnTileActionListener { op, x, y, z, _, overscaledZ, source ->
        val key = "$source/$overscaledZ/$z/$x/$y"
        when (op) {
            org.maplibre.android.tile.TileOperation.RequestedFromCache, org.maplibre.android.tile.TileOperation.RequestedFromNetwork ->
                requested.putIfAbsent(key, System.nanoTime())
            org.maplibre.android.tile.TileOperation.EndParse -> requested.remove(key)?.let { t ->
                tileMs.getOrPut(source) { java.util.Collections.synchronizedList(ArrayList()) } += (System.nanoTime() - t) / 1e6
            }
            org.maplibre.android.tile.TileOperation.Cancelled -> requested.remove(key)
            org.maplibre.android.tile.TileOperation.Error -> { requested.remove(key); failed.merge(source, 1, Int::plus) }
            else -> Unit
        }
    }
    fun pending(): List<String> = requested.keys.sorted()
    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            // How long after its vsync the main thread got to this frame: anything it was busy with shows here.
            late += (System.nanoTime() - frameTimeNanos) / 1e6
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private var cpuBefore = emptyMap<String, Long>()

    /** CPU time by thread name in ticks (10 ms), digits dropped so pooled threads add up. */
    private fun threadCpu(): Map<String, Long> = java.io.File("/proc/self/task").listFiles().orEmpty().mapNotNull { task ->
        runCatching {
            val stat = java.io.File(task, "stat").readText()
            val name = stat.substringAfter('(').substringBeforeLast(')').trimEnd { it.isDigit() || it == '-' || it == '#' || it == ' ' }
            val fields = stat.substringAfterLast(')').trim().split(' ')
            name to fields[11].toLong() + fields[12].toLong()
        }.getOrNull()
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }

    fun begin() = ImageryProbe.onMain {
        cpuBefore = threadCpu()
        running = true
        view.addOnDidFinishRenderingFrameListener(mapListener)
        view.addOnTileActionListener(tileListener)
        Choreographer.getInstance().postFrameCallback(tick)
    }

    /**
     * Milliseconds from now until the last frame that was needed: the map has drawn everything once a
     * complete frame is followed by a quiet spell. MapLibre's idle event is not used, since it can fire
     * before a listener is added. Gives up after [timeoutMs] and returns that.
     */
    fun settle(timeoutMs: Long = 30_000, quietMs: Long = 400): Long {
        val from = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - from < timeoutMs) {
            val last = lastFrame
            // Nothing was drawn at all: the view did not change, so there is nothing to wait for.
            if (last == 0L && SystemClock.elapsedRealtime() - from >= 1500) return 0
            if (complete && SystemClock.elapsedRealtime() - last >= quietMs) return (last - from).coerceAtLeast(0)
            SystemClock.sleep(20)
        }
        return timeoutMs
    }

    fun end(): JSONObject {
        ImageryProbe.onMain { running = false; view.removeOnDidFinishRenderingFrameListener(mapListener); view.removeOnTileActionListener(tileListener) }
        val intervals = frameAt.zipWithNext { a, b -> (b - a) / 1e6 }
        val cpu = JSONObject()
        threadCpu().map { (name, ticks) -> name to (ticks - (cpuBefore[name] ?: 0)) * 10 }.filter { it.second >= 20 }
            .sortedByDescending { it.second }.take(12).forEach { (name, ms) -> cpu.put(name, ms) }
        // Request to parsed, per source: what a fast pan waits for before a tile can be drawn.
        val tiles = JSONObject()
        tileMs.forEach { (source, ms) -> tiles.put(source, summary(ms.toList())) }
        // Count on the test side. R8 can specialise the host's Kotlin Grouping implementation
        // for callers in the host APK, which does not include this separately installed probe.
        val pending = mutableMapOf<String, Int>()
        for (key in requested.keys) {
            val source = key.substringBefore('/')
            pending[source] = (pending[source] ?: 0) + 1
        }
        return JSONObject().put("cpuMsByThread", cpu).put("tileRequestToParsedMs", tiles)
            .put("tilesNeverFinished", JSONObject(pending)).put("tileErrors", JSONObject(failed.toMap()))
            .put("textureUploadKbPerFrame", summary(uploads)).put("mapFrameIntervalMs", summary(intervals)).put("mapEncodeMs", summary(encode))
            .put("mapGpuMs", summary(gpu)).put("drawCalls", summary(draws)).put("mainThreadLateMs", summary(late))
    }

    private fun summary(values: List<Double>): JSONObject {
        val s = values.sorted()
        fun p(q: Double) = if (s.isEmpty()) null else Math.round(s[((s.size - 1) * q).toInt()] * 100) / 100.0
        return JSONObject().put("n", s.size).put("mean", if (s.isEmpty()) null else Math.round(s.average() * 100) / 100.0)
            .put("p50", p(.5)).put("p90", p(.9)).put("p99", p(.99)).put("max", p(1.0))
            .put("over8_4", s.count { it > 8.4 }).put("over16_7", s.count { it > 16.7 }).put("over33_4", s.count { it > 33.4 })
    }
}
