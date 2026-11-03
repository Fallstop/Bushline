package nz.bushline.app.map

import android.util.Log
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.RenderingStats

/**
 * Debug builds only: MapLibre's own per-frame encode and GPU render times, summarised every
 * [WINDOW] frames, so a style change (hillshade on or off) can be measured on the map's GL thread,
 * which gfxinfo does not see.
 */
object FrameStats {
    private const val WINDOW = 240
    private const val TAG = "FrameStats"

    fun attach(view: MapView) {
        val encode = DoubleArray(WINDOW); val render = DoubleArray(WINDOW); val draws = IntArray(WINDOW)
        var n = 0
        view.addOnDidFinishRenderingFrameListener(object : MapView.OnDidFinishRenderingFrameWithStatsListener {
            override fun onDidFinishRenderingFrame(fully: Boolean, stats: RenderingStats) {
                encode[n] = stats.encodingTime * 1000; render[n] = stats.renderingTime * 1000; draws[n] = stats.numDrawCalls
                // Raw frames for host-side aggregation: adb shell setprop log.tag.FrameStats DEBUG
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "f %.3f %.3f %d".format(encode[n], render[n], draws[n]))
                if (++n < WINDOW) return
                n = 0
                fun p(a: DoubleArray, q: Double) = a.sorted()[((a.size - 1) * q).toInt()]
                Log.i(TAG, "frames=%d encode p50/p90/p99=%.2f/%.2f/%.2f ms render p50/p90/p99=%.2f/%.2f/%.2f ms draws p50=%d textures=%d KB".format(
                    WINDOW, p(encode, .5), p(encode, .9), p(encode, .99), p(render, .5), p(render, .9), p(render, .99),
                    draws.sorted()[WINDOW / 2], stats.memTextures / 1024))
            }
        })
    }
}
