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
class TileCacheInterceptor(private val dir: File, private val route: CodecRoute?) : Interceptor {
    private val decoder = Executors.newSingleThreadExecutor { Thread(it, "tile-decode") }
    val decodeNs = ArrayList<Long>()
    var fetched = 0; private set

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
        if (route == null) return builder.code(200).body(bytes.toResponseBody("image/avif".toMediaType())).build()
        val bmp = decoder.submit<ByteArray> {
            val t0 = System.nanoTime()
            val out = route.bmp(Tile(key, "map", bytes)).copyOf()
            synchronized(decodeNs) { decodeNs += System.nanoTime() - t0 }
            out
        }.get()
        return builder.code(200).body(bmp.toResponseBody("image/bmp".toMediaType())).build()
    }

    fun close() { decoder.submit { route?.close() }.get(); decoder.shutdown() }
}

/**
 * `am start -n nz.bushline.av1bench/.MapBenchActivity --es route platform|session:<color>+<alpha> --es layer aerial
 *  --es release <id> --es label <name>`: flies a fixed camera path, then writes files/results/<label>.json.
 */
class MapBenchActivity : Activity() {
    private lateinit var mapView: MapView
    private lateinit var interceptor: TileCacheInterceptor
    private val frames = ArrayList<Long>()
    private val steps = JSONArray()
    private var recording = false
    private val args by lazy { intent.extras ?: Bundle() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val spec = args.getString("route") ?: "platform"
        val route = if (spec == "platform") null else spec.removePrefix("session:").split('+')
            .let { CodecRoute(it[0], it.getOrElse(1) { Bench.SW }) }
        val layer = args.getString("layer") ?: "aerial"
        val cache = File(filesDir, "tiles/$layer").apply { mkdirs() }
        interceptor = TileCacheInterceptor(cache, route)
        MapLibre.getInstance(this)
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
        mapView = MapView(this)
        setContentView(mapView)
        mapView.onCreate(null)
        mapView.addOnDidFinishRenderingFrameListener { _, _, _ -> if (recording) frames += SystemClock.elapsedRealtimeNanos() }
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
        val cpu0 = Process.getElapsedCpuTime()
        val t0 = SystemClock.elapsedRealtimeNanos()
        recording = true
        for (pos in FLIGHTS.getValue(layer).drop(1)) {
            val lock = Object()
            var idleNs = -1L
            val s = SystemClock.elapsedRealtimeNanos()
            runOnUiThread {
                map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 1500, object : MapLibreMap.CancelableCallback {
                    override fun onCancel() = done()
                    override fun onFinish() = done()
                    fun done() = awaitIdle(map, s) { ns -> synchronized(lock) { idleNs = ns; lock.notifyAll() } }
                })
            }
            synchronized(lock) { val end = System.currentTimeMillis() + 20_000; while (idleNs < 0 && System.currentTimeMillis() < end) lock.wait(1000) }
            steps.put(JSONObject().put("zoom", pos.zoom).put("toIdleMs", idleNs / 1e6))
        }
        recording = false
        val t1 = SystemClock.elapsedRealtimeNanos()
        val cpu = Process.getElapsedCpuTime() - cpu0
        Thread.sleep(args.getString("idleAfterMs")?.toLong() ?: 0)
        val gaps = frames.zipWithNext { a, b -> b - a }.filter { it < 250_000_000L }
        val summary = JSONObject().put("route", args.getString("route") ?: "platform").put("layer", layer)
            .put("bootStartNs", t0).put("bootEndNs", t1).put("wallMs", (t1 - t0) / 1e6).put("appCpuMs", cpu)
            .put("frames", frames.size).put("frameInterval", Stats.of(gaps))
            .put("over8ms", gaps.count { it > 8_400_000L }.toDouble() / gaps.size.coerceAtLeast(1))
            .put("over16ms", gaps.count { it > 16_700_000L }.toDouble() / gaps.size.coerceAtLeast(1))
            .put("toIdle", Stats.of((0 until steps.length()).map { (steps.getJSONObject(it).getDouble("toIdleMs") * 1e6).toLong() }))
            .put("decodes", interceptor.decodeNs.size).put("decode", Stats.of(interceptor.decodeNs))
            .put("fetchedFromServer", interceptor.fetched)
            .put("pssKb", Debug.getPss()).put("nativeHeapKb", Debug.getNativeHeapAllocatedSize() / 1024)
            // Shape-compatible with tools/energy.py, which reads latency, tiles and tilesPerSec.
            .put("tiles", interceptor.decodeNs.size.coerceAtLeast(1)).put("latency", Stats.of(gaps)).put("tilesPerSec", 0)
            .put("threads", 1).put("newSessions", 0).put("setupMsTotal", 0).put("staleFrames", 0)
            .put("appCpuMsPerTile", 0)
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
        private fun cam(lat: Double, lon: Double, z: Double) = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(z).build()
        /** Zoom values are MapLibre zooms; 512 px tiles load at one level below. */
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
