package nz.bushline.app

import android.app.Activity
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Asks the real renderer what it drew: proof that tiles were decoded from local PMTiles, not just that a style loaded. */
object RenderProbe {
    private val LAYERS = arrayOf("vec-earth", "vec-water", "vec-wood", "vec-road", "vec-path", "doc-track")

    fun renderedFeatureCount(activity: Activity, timeoutMs: Long = 20_000, layers: Array<String> = LAYERS): Int {
        val view = find(activity.window.decorView) ?: return 0
        val map = awaitMap(view) ?: return 0
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var count = 0
        while (SystemClock.uptimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                count = map.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), *layers).size
            }
            if (count > 0) return count
            Thread.sleep(250)
        }
        return count
    }

    private fun awaitMap(view: MapView): MapLibreMap? {
        var map: MapLibreMap? = null
        val latch = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { view.getMapAsync { map = it; latch.countDown() } }
        return if (latch.await(10, TimeUnit.SECONDS)) map else null
    }

    fun find(v: View): MapView? = when (v) {
        is MapView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
        else -> null
    }
}
