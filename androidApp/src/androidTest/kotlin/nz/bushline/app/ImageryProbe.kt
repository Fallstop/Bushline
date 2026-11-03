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
