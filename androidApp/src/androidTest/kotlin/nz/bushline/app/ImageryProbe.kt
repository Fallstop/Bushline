package nz.bushline.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** Device-side helpers for checking what the real renderer drew. */
object ImageryProbe {
    fun graph(activity: Activity) = (activity.application as BushlineApplication).graph

    fun map(activity: Activity): MapLibreMap {
        val view = RenderProbe.find(activity.window.decorView) ?: error("no MapView")
        var map: MapLibreMap? = null
        val latch = CountDownLatch(1)
        onMain { view.getMapAsync { map = it; latch.countDown() } }
        check(latch.await(10, TimeUnit.SECONDS)) { "map not ready" }
        return map!!
    }

    /**
     * The app's map once its own style has loaded. A test that sets its own style before then is
     * overwritten by the app's, whose release tiles then go through the test's HTTP client. Polled in
     * [ComposeTestRule.waitUntil], which also advances the frame clock the app's style effect runs on.
     */
    fun settledMap(rule: androidx.compose.ui.test.junit4.ComposeTestRule, activity: Activity): MapLibreMap {
        rule.waitUntil(30_000) { RenderProbe.find(activity.window.decorView) != null }
        val m = map(activity)
        // A release refresh that finds a newer release restyles the map; let that happen first.
        fun settled(): Boolean {
            var ready = false
            onMain {
                val tiles = graph(activity).tiles
                ready = tiles.loaded.value && tiles.refreshDone.value && !nz.bushline.app.map.MapBridge.restyling.value &&
                    nz.bushline.app.map.MapBridge.style.value != null && m.style?.isFullyLoaded == true
            }
            return ready
        }
        rule.waitUntil(60_000) { settled() }
        // The effects keyed on the new style run on the next composition; let them finish first.
        rule.waitForIdle()
        rule.waitUntil(30_000) { settled() }
        return m
    }

    fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    /**
     * Moves and waits for MapLibre's idle event: every needed tile loaded and drawn. Earlier frames
     * may show a blurry overzoomed parent tile, which says nothing about z18 placement.
     */
    fun move(activity: Activity, map: MapLibreMap, lat: Double, lon: Double, zoom: Double): Long {
        val view = RenderProbe.find(activity.window.decorView)!!
        val latch = CountDownLatch(1)
        val listener = MapView.OnDidBecomeIdleListener { latch.countDown() }
        val start = android.os.SystemClock.elapsedRealtime()
        onMain {
            view.addOnDidBecomeIdleListener(listener)
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), zoom))
        }
        check(latch.await(20, TimeUnit.SECONDS)) { "map never became idle" }
        val ms = android.os.SystemClock.elapsedRealtime() - start
        onMain { view.removeOnDidBecomeIdleListener(listener) }
        return ms
    }

    fun snapshot(map: MapLibreMap): Bitmap {
        var bmp: Bitmap? = null
        val latch = CountDownLatch(1)
        onMain { map.snapshot { bmp = it; latch.countDown() } }
        check(latch.await(10, TimeUnit.SECONDS)) { "no snapshot" }
        return bmp!!
    }

    fun screen(map: MapLibreMap, lat: Double, lon: Double): Pair<Int, Int> {
        var p: android.graphics.PointF? = null
        onMain { p = map.projection.toScreenLocation(LatLng(lat, lon)) }
        return p!!.x.roundToInt() to p!!.y.roundToInt()
    }

    /** Mean RGB of a (2r+1)² block. */
    fun rgb(b: Bitmap, x: Int, y: Int, r: Int = 2): IntArray {
        val sum = IntArray(3)
        var n = 0
        for (yy in y - r..y + r) for (xx in x - r..x + r) {
            val c = b.getPixel(xx.coerceIn(0, b.width - 1), yy.coerceIn(0, b.height - 1))
            sum[0] += Color.red(c); sum[1] += Color.green(c); sum[2] += Color.blue(c); n++
        }
        return IntArray(3) { sum[it] / n }
    }

    fun maxDiff(a: IntArray, b: List<Int>) = (0..2).maxOf { abs(a[it] - b[it]) }
    fun maxDiff(a: List<Int>, b: List<Int>) = (0..2).maxOf { abs(a[it] - b[it]) }

    fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    /** Mean RGB of texels [x0, x1) × [y0, y1). */
    fun mean(px: IntArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int): List<Int> {
        val s = LongArray(3); var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val c = px[y * width + x]; s[0] += Color.red(c); s[1] += Color.green(c); s[2] += Color.blue(c); n++
        }
        return s.map { (it / n).toInt() }
    }

    /** Polls rendered frames until [ok] holds or the timeout passes; returns the last frame's verdict. */
    fun <T> untilRendered(map: MapLibreMap, timeoutMs: Long = 15_000, sample: (Bitmap) -> T, ok: (T) -> Boolean): T {
        val end = System.currentTimeMillis() + timeoutMs
        var last: T
        do {
            val b = snapshot(map)
            last = sample(b)
            b.recycle()
            if (ok(last)) return last
            Thread.sleep(200)
        } while (System.currentTimeMillis() < end)
        return last
    }
}
