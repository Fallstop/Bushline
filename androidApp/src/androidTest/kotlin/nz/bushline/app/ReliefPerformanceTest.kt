package nz.bushline.app

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.download.sha256
import nz.bushline.app.tileapi.DemFillInterceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.snapshotter.MapSnapshotter
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/** Compares the final GPU hillshade from raw WebP to the legacy lossless PNG fill.
 * Requires the national-dem fixture and Bushline's native build. */
@RunWith(AndroidJUnit4::class)
class ReliefPerformanceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val assets get() = inst.context.assets
    private fun table(name: String) = assets.open("national-dem/$name.tsv").bufferedReader().useLines { lines ->
        lines.map { it.split('\t') }.toList()
    }
    private val tiles by lazy {
        table("tiles").associate { (z, x, y) ->
            "$z/$x/$y" to assets.open("national-dem/$z-$x-$y.webp").use { it.readBytes() }
        }
    }
    private data class View(val name: String, val x: Double, val y: Double, val count: Int = 1) {
        val centre get() = LatLng(Math.toDegrees(atan(sinh(PI * (1 - 2 * y / 8192)))), x * 360 / 8192 - 180)
    }

    @Test fun nativeReliefMatchesJavaFill() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineReliefPerformance") == "true")
        assumeTrue(BuildConfig.NATIVE_AVIF)
        val views = table("views").map { (name, x, y, n) -> View(name, x.toDouble(), y.toDouble(), n.toInt()) }
        val app = inst.targetContext.applicationContext as BushlineApplication
        val http = OkHttpClient()
        assertEquals(6, views.size)
        assertEquals(9, tiles.size)
        inst.runOnMainSync { MapLibre.getInstance(app); MapLibre.setConnected(true) }
        try {
            // An opaque zero at sea is the old -10,000 m cliff. At least one
            // coastal view must detect it, proving the comparison sees the mask.
            val cliff = render(http, views.first(), "cliff", -1)
            val expected = mutableMapOf<String, String>()
            for ((run, mode) in listOf("java", "native", "native", "java").withIndex()) {
                for (view in views) {
                    val image = render(http, view, mode, run)
                    if (run == 0) expected[view.name] = image
                    else assertEquals("${view.name} run $run", expected.getValue(view.name), image)
                }
            }
            assertNotEquals("Coast not visible", cliff, expected.getValue(views.first().name))
        } finally {
            inst.runOnMainSync { MapLibre.setConnected(null); app.graph.tiles.startHttpForTest() }
            http.connectionPool.evictAll()
        }
    }

    private fun render(http: OkHttpClient, view: View, mode: String, run: Int): String {
        val hits = AtomicInteger()
        val wire = AtomicLong()
        val prepare = AtomicLong()
        val client = http.newBuilder().addInterceptor { chain ->
            val t = System.nanoTime()
            chain.proceed(chain.request()).also { r ->
                if (r.code == 200) {
                    prepare.addAndGet(System.nanoTime() - t)
                    wire.addAndGet(r.body!!.contentLength())
                    hits.incrementAndGet()
                }
            }
        }.apply {
            if (mode != "native") addInterceptor(DemFillInterceptor { if (mode == "java") 100_000 else 0 })
        }.addInterceptor { chain ->
            val request = chain.request()
            val tile = tiles[request.url.encodedPath.substringAfter("/t/elevation/")]
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (tile == null) 204 else 200).message("OK").header("Cache-Control", "no-store")
                .body((tile ?: byteArrayOf()).toResponseBody("image/webp".toMediaType())).build()
        }.build()
        val id = System.nanoTime()
        val style = """{"version":8,"sources":{"h":{"type":"raster-dem","encoding":"mapbox",
            "tiles":["https://bushline.invalid/v1/r/proof$id/t/elevation/{z}/{x}/{y}"],
            "tileSize":512,"minzoom":13,"maxzoom":13}},"layers":[
            {"id":"paper","type":"background","paint":{"background-color":"#d3d9d5"}},
            {"id":"shade","type":"hillshade","source":"h","paint":{"hillshade-exaggeration":0.8}}]}"""
        val camera = CameraPosition.Builder().target(view.centre).zoom(13.2).build()
        val done = CountDownLatch(1)
        lateinit var snapshotter: MapSnapshotter
        var image: Bitmap? = null
        var error: String? = null
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
        val bytes = allocated()
        val start = System.nanoTime()
        inst.runOnMainSync {
            HttpRequestUtil.setOkHttpClient(client)
            val opts = MapSnapshotter.Options(384, 384).withPixelRatio(1f).withLogo(false).withAttribution(false)
                .withStyleBuilder(Style.Builder().fromJson(style)).withCameraPosition(camera)
            snapshotter = MapSnapshotter(inst.targetContext, opts)
            snapshotter.start({ image = it.bitmap; done.countDown() }, { error = it; done.countDown() })
        }
        try {
            assertTrue("No snapshot", done.await(12, TimeUnit.SECONDS))
            val us = (System.nanoTime() - start) / 1000
            val allocation = allocated() - bytes
            val bmp = checkNotNull(image) { "Snapshot failed: $error" }
            assertEquals("Fixture misses at ${view.name}", view.count, hits.get())
            val pixels = ByteBuffer.allocate(bmp.byteCount)
            bmp.copyPixelsToBuffer(pixels)
            pixels.rewind()
            val rgb = pixels.asIntBuffer()
            assertTrue("Empty hillshade", (1 until rgb.limit()).any { rgb.get(it) != rgb.get(0) })
            val hash = sha256(pixels.array())
            Log.i("BushlineRelief", "view=${view.name} mode=$mode run=$run us=$us allocated=$allocation " +
                "tiles=${hits.get()} bytes=${wire.get()} prepare=${prepare.get() / 1000} sha=$hash")
            return hash
        } finally { inst.runOnMainSync { snapshotter.cancel() } }
    }
}
