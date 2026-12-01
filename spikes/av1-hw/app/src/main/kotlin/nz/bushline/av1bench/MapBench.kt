package nz.bushline.av1bench

import android.app.Activity
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Tile bytes from a local file cache (filled from the dev server on first use), like an installed offline area.
 * With a codec route, AVIF is decoded here on one long-lived session and MapLibre receives an uncompressed BMP.
 */
class TileCacheInterceptor(private val dir: File, private val routes: List<CodecRoute>) : Interceptor {
    // One thread per session; each thread owns one route, so a session is never used concurrently.
    private val pool = routes.map { r -> r to Executors.newSingleThreadExecutor { Thread(it, "tile-decode") } }
    private val nextRoute = java.util.concurrent.atomic.AtomicInteger()
    val decodeNs = ArrayList<Long>()
    @Volatile var fetched = 0; private set
    val served = java.util.concurrent.atomic.AtomicInteger()
    val skippedCancelled = java.util.concurrent.atomic.AtomicInteger()
    val fallbacks = java.util.concurrent.atomic.AtomicInteger()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val key = MessageDigest.getInstance("SHA-1").digest(req.url.encodedPath.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(dir, key)
        val bytes: ByteArray? = if (file.exists()) file.readBytes().takeIf { it.isNotEmpty() } else {
            chain.proceed(req).use { r ->
                val b = if (r.code == 200) r.body!!.bytes() else ByteArray(0)
                synchronized(this) { fetched++ }
                File(dir, "$key.tmp").apply { writeBytes(b); renameTo(file) }
                b.takeIf { it.isNotEmpty() }
            }
        }
        val builder = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("cached")
        if (bytes == null) return builder.code(204).body(ByteArray(0).toResponseBody(null)).build()
        val call = chain.call()
        // OkHttp drops responses to cancelled calls, so only live calls count as tiles handed to MapLibre.
        fun deliver(r: Response) = r.also { if (!call.isCanceled()) served.incrementAndGet() }
        if (routes.isEmpty()) return deliver(builder.code(200).body(bytes.toResponseBody("image/avif".toMediaType())).build())
        val (route, exec) = pool[Math.floorMod(nextRoute.getAndIncrement(), pool.size)]
        val bmp = try {
            exec.submit<ByteArray?> {
                // MapLibre cancels many requests while panning; don't spend a shared session on those.
                if (call.isCanceled()) { skippedCancelled.incrementAndGet(); return@submit null }
                val t0 = System.nanoTime()
                val out = route.bmp(Tile(key, "map", bytes)).copyOf()
                synchronized(decodeNs) { decodeNs += System.nanoTime() - t0 }
                out
            }.get() ?: throw java.io.IOException("Canceled")
        } catch (e: java.util.concurrent.ExecutionException) {
            fallbacks.incrementAndGet()
            Log.w(Bench.TAG, "decode failed, platform fallback", e.cause)
            return deliver(builder.code(200).body(bytes.toResponseBody("image/avif".toMediaType())).build())
        }
        return deliver(builder.code(200).body(bmp.toResponseBody("image/bmp".toMediaType())).build())
    }

    fun stale() = pool.sumOf { (r, e) -> e.submit<Int> { r.staleNow() }.get() }
    fun close() = pool.forEach { (r, e) -> e.submit { r.close() }.get(); e.shutdown() }
}

/**
 * `am start -n nz.bushline.av1bench/.MapBenchActivity --es route platform|session:<color>+<alpha> --es layer aerial
 *  --es release <id> --es label <name>`: flies a fixed camera path, then writes files/results/<label>.json.
 */
class MapBenchActivity : Activity() {
    private lateinit var mapView: MapView
    private lateinit var interceptor: TileCacheInterceptor
    /** One rendered frame: camera step, whether the camera was still animating, time, MapLibre encode/render ms. */
    private class Frame(val step: Int, val animating: Boolean, val ns: Long, val encodeS: Double, val renderS: Double)
    private val frames = java.util.Collections.synchronizedList(ArrayList<Frame>())
    @Volatile private var step = -1
    @Volatile private var animating = false
    private val steps = JSONArray()
    @Volatile private var recording = false
    private val args by lazy { intent.extras ?: Bundle() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val spec = args.getString("route") ?: "platform"
        val sessions = args.getString("sessions")?.toInt() ?: 1
        val routes = if (spec == "platform") emptyList() else spec.removePrefix("session:").split('+')
            .let { c -> List(sessions) { CodecRoute(c[0], c.getOrElse(1) { Bench.SW }, shareAlpha = args.getString("shareAlpha") == "true") } }
        val layer = args.getString("layer") ?: "aerial"
        val cache = File(filesDir, "tiles/$layer").apply { mkdirs() }
        interceptor = TileCacheInterceptor(cache, routes)
        MapLibre.getInstance(this)
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
        mapView = MapView(this)
        setContentView(mapView)
        mapView.onCreate(null)
        mapView.addOnDidFinishRenderingFrameListener { _, encode, render ->
            if (recording && step >= 0) frames += Frame(step, animating, SystemClock.elapsedRealtimeNanos(), encode, render)
        }
        mapView.getMapAsync { map -> start(map, layer) }
    }

    private fun start(map: MapLibreMap, layer: String) {
        val origin = args.getString("origin") ?: "http://127.0.0.1:8088"
        val release = requireNotNull(args.getString("release")) { "release extra required" }
        val (minZ, maxZ) = if (layer == "topo50") 8 to 13 else if (layer == "satellite") 0 to 12 else 12 to 18
        val style = """{"version":8,"sources":{"r":{"type":"raster","tileSize":512,"minzoom":$minZ,"maxzoom":$maxZ,
            "tiles":["$origin/v1/r/$release/t/$layer/{z}/{x}/{y}"]}},
            "layers":[{"id":"bg","type":"background","paint":{"background-color":"#ffffff"}},{"id":"r","type":"raster","source":"r"}]}"""
        map.setStyle(Style.Builder().fromJson(style)) { s ->
            // Volatile keeps 1 MiB BMP tiles (and, in the platform route, AVIF) out of MapLibre's SQLite ambient cache.
            s.getSource("r")!!.setVolatile(true)
            map.moveCamera(CameraUpdateFactory.newCameraPosition(FLIGHTS.getValue(layer).first()))
            awaitIdle(map, SystemClock.elapsedRealtimeNanos()) { Thread { runFlight(map, layer) }.start() }
        }
    }

    private fun awaitIdle(map: MapLibreMap, since: Long, then: (Long) -> Unit) {
        lateinit var l: MapView.OnDidBecomeIdleListener
        l = MapView.OnDidBecomeIdleListener { mapView.removeOnDidBecomeIdleListener(l); then(SystemClock.elapsedRealtimeNanos() - since) }
        mapView.addOnDidBecomeIdleListener(l)
    }

    private fun runFlight(map: MapLibreMap, layer: String) {
        Thread.sleep(args.getString("idleBeforeMs")?.toLong() ?: 0)
        // tools/energy.py reads codec-process CPU when this marker appears and disappears.
        val marker = File(getExternalFilesDir(null), "running").apply { writeText("map") }
        val cpu0 = Process.getElapsedCpuTime()
        val gc0 = GC_STATS.associateWith { Debug.getRuntimeStat(it)?.toLongOrNull() ?: 0L }
        var pssMax = 0
        var heapMaxKb = 0L
        // Transient copies peak during tile bursts, so memory is sampled through the flight, not only at its end.
        val sampler = Thread {
            while (!Thread.currentThread().isInterrupted) {
                val rt = Runtime.getRuntime()
                heapMaxKb = maxOf(heapMaxKb, (rt.totalMemory() - rt.freeMemory() + Debug.getNativeHeapAllocatedSize()) / 1024)
                pssMax = maxOf(pssMax, Debug.getPss().toInt())
                try { Thread.sleep(500) } catch (_: InterruptedException) { break }
            }
        }.apply { start() }
        val t0 = SystemClock.elapsedRealtimeNanos()
        val served0 = interceptor.served.get()
        val decodes0 = synchronized(interceptor.decodeNs) { interceptor.decodeNs.size }
        var timeouts = 0
        recording = true
        for ((i, pos) in FLIGHTS.getValue(layer).drop(1).withIndex()) {
            val lock = Object()
            var idleNs = -1L
            var animEnd = 0L
            step = i
            animating = true
            val s = SystemClock.elapsedRealtimeNanos()
            runOnUiThread {
                map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 1500, object : MapLibreMap.CancelableCallback {
                    override fun onCancel() = done()
                    override fun onFinish() = done()
                    fun done() {
                        animEnd = SystemClock.elapsedRealtimeNanos(); animating = false
                        awaitIdle(map, s) { ns -> synchronized(lock) { idleNs = ns; lock.notifyAll() } }
                    }
                })
            }
            synchronized(lock) { val end = System.currentTimeMillis() + 20_000; while (idleNs < 0 && System.currentTimeMillis() < end) lock.wait(1000) }
            step = -1
            animating = false
            if (idleNs < 0) timeouts++
            // The 1.5 s animation is fixed; what decode can change is the wait for tiles after it ends.
            steps.put(JSONObject().put("zoom", pos.zoom).put("toIdleMs", if (idleNs < 0) JSONObject.NULL else idleNs / 1e6)
                .put("afterAnimationMs", if (idleNs < 0) JSONObject.NULL else (s + idleNs - animEnd) / 1e6))
        }
        recording = false
        val served = interceptor.served.get() - served0
        val decodeNs = synchronized(interceptor.decodeNs) { interceptor.decodeNs.drop(decodes0) }
        val t1 = SystemClock.elapsedRealtimeNanos()
        val cpu = Process.getElapsedCpuTime() - cpu0
        marker.delete()
        sampler.interrupt(); sampler.join()
        val gc = JSONObject().apply { for (k in GC_STATS) put(k, (Debug.getRuntimeStat(k)?.toLongOrNull() ?: 0L) - gc0.getValue(k)) }
        val pss = Debug.getPss()
        Thread.sleep(args.getString("idleAfterMs")?.toLong() ?: 0)
        // Jank only while the camera moves: afterwards MapLibre draws only when a tile arrives, so gaps there are waits.
        val all = synchronized(frames) { frames.toList() }
        fun gapsOf(phase: Boolean) = all.filter { it.animating == phase }.groupBy { it.step }
            .values.flatMap { f -> f.zipWithNext { a, b -> b.ns - a.ns } }
        val gaps = gapsOf(true)
        val waits = gapsOf(false)
        val anim = all.filter { it.animating }
        // The legacy frame listener reports MapLibre's encode and render times in seconds.
        fun seconds(v: List<Double>) = Stats.of(v.map { (it * 1e9).toLong() })
        fun stepStats(k: String) = Stats.of((0 until steps.length()).map { steps.getJSONObject(it) }
            .filter { !it.isNull(k) }.map { (it.getDouble(k) * 1e6).toLong() })
        val summary = JSONObject().put("route", args.getString("route") ?: "platform").put("layer", layer)
            .put("bootStartNs", t0).put("bootEndNs", t1).put("wallMs", (t1 - t0) / 1e6).put("appCpuMs", cpu)
            .put("frames", all.size).put("frameInterval", Stats.of(gaps)).put("postAnimationGaps", Stats.of(waits))
            .put("encode", seconds(anim.map { it.encodeS })).put("render", seconds(anim.map { it.renderS }))
            .put("over8ms", gaps.count { it > 8_400_000L }.toDouble() / gaps.size.coerceAtLeast(1))
            .put("over16ms", gaps.count { it > 16_700_000L }.toDouble() / gaps.size.coerceAtLeast(1))
            .put("toIdle", stepStats("toIdleMs")).put("afterAnimation", stepStats("afterAnimationMs"))
            .put("timeouts", timeouts).put("fallbacks", interceptor.fallbacks.get())
            .put("decodes", decodeNs.size).put("decode", Stats.of(decodeNs))
            .put("fetchedFromServer", interceptor.fetched)
            .put("pssKb", pss).put("pssMaxKb", pssMax).put("heapMaxKb", heapMaxKb).put("gc", gc)
            .put("refreshHz", display?.refreshRate).put("nativeHeapKb", Debug.getNativeHeapAllocatedSize() / 1024)
            .put("sessions", args.getString("sessions")?.toInt() ?: 1).put("skippedCancelled", interceptor.skippedCancelled.get())
            // "tiles" counts tiles handed to MapLibre on every route, so per-tile energy compares across routes.
            .put("tiles", served.coerceAtLeast(1)).put("staleFrames", interceptor.stale())
            .put("appCpuMsPerTile", cpu.toDouble() / served.coerceAtLeast(1)).put("warmupTiles", 0)
            .put("settings", JSONObject().apply { for (k in args.keySet()) put(k, args.get(k)?.toString()) })
        val label = args.getString("label") ?: "map"
        val dir = File(getExternalFilesDir(null), "results").apply { mkdirs() }
        File(dir, "$label.json.tmp").apply { writeText(JSONObject().put("summary", summary).put("steps", steps).toString(1)); renameTo(File(dir, "$label.json")) }
        Log.i(Bench.TAG, "map flight done $summary")
        runOnUiThread { finish() }
    }

    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() { super.onResume(); mapView.onResume() }
    override fun onPause() { mapView.onPause(); super.onPause() }
    override fun onStop() { mapView.onStop(); super.onStop() }
    override fun onDestroy() { mapView.onDestroy(); interceptor.close(); super.onDestroy() }

    companion object {
        private val GC_STATS = listOf("art.gc.gc-count", "art.gc.gc-time", "art.gc.blocking-gc-count", "art.gc.blocking-gc-time")
        private fun cam(lat: Double, lon: Double, z: Double) = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(z).build()
        /** Twelve camera positions, so eleven timed steps. Zoom values are MapLibre zooms. */
        val FLIGHTS = mapOf(
            "aerial" to listOf(cam(-40.8567, 172.9989, 15.5), cam(-40.8500, 173.0150, 15.5), cam(-40.8500, 173.0150, 17.0),
                cam(-40.8530, 173.0060, 17.0), cam(-40.8530, 173.0060, 18.5), cam(-40.8560, 172.9990, 18.5),
                cam(-40.8560, 172.9990, 16.0), cam(-40.8650, 172.9900, 16.0), cam(-40.8650, 172.9900, 14.0),
                cam(-40.8300, 173.0200, 14.0), cam(-40.8300, 173.0200, 16.5), cam(-40.8400, 173.0050, 16.5)),
            "topo50" to listOf(cam(-40.8567, 172.9989, 12.0), cam(-40.8300, 173.0500, 12.0), cam(-40.8300, 173.0500, 13.5),
                cam(-40.8500, 173.0000, 13.5), cam(-40.8500, 173.0000, 14.5), cam(-40.8700, 172.9700, 14.5),
                cam(-40.8700, 172.9700, 11.0), cam(-40.9500, 172.9000, 11.0), cam(-40.9500, 172.9000, 13.0),
                cam(-40.9000, 172.9500, 13.0), cam(-40.9000, 172.9500, 12.0), cam(-40.8567, 172.9989, 12.0)),
        )
    }
}
