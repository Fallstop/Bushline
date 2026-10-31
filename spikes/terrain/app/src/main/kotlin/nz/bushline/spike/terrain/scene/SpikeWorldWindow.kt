package nz.bushline.spike.terrain.scene

import android.content.Context
import android.util.Log
import earth.worldwind.WorldWindow
import earth.worldwind.frame.Frame
import earth.worldwind.render.RenderResourceCache
import java.util.concurrent.atomic.AtomicInteger
import javax.microedition.khronos.opengles.GL10

/**
 * WorldWindow with an explicit GPU resource budget and counters that let tests prove frames stop while paused.
 * WorldWindow already renders only when dirty (RENDERMODE_WHEN_DIRTY); [isHostPaused] closes the remaining gap of
 * redraw requests posted by gestures or animators between pause and surface teardown.
 */
class SpikeWorldWindow(context: Context) : WorldWindow(
    context,
    renderResourceCache = RenderResourceCache(context, RENDER_CACHE_BYTES),
) {
    val assembledFrames = AtomicInteger()
    val drawnFrames = AtomicInteger()

    @Volatile
    var isHostPaused = false
        private set

    override fun renderFrame(frame: Frame) {
        val n = assembledFrames.incrementAndGet()
        super.renderFrame(frame)
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            val terrain = engine.frameController.lastTerrains.values.firstOrNull()
            Log.d(TAG, "frame $n pick=${frame.isPickMode} paused=$isHostPaused viewport=${engine.viewport} terrain=${terrain?.sector}")
        }
    }

    override fun onDrawFrame(unused: GL10) {
        drawnFrames.incrementAndGet()
        super.onDrawFrame(unused)
    }

    override fun doRequestRedraw() {
        if (!isHostPaused) super.doRequestRedraw()
    }

    override fun onPause() {
        isHostPaused = true
        super.onPause()
    }

    override fun onResume() {
        isHostPaused = false
        super.onResume()
    }

    companion object {
        const val TAG = "SpikeWorldWindow"

        /** Textures and GL buffers; WorldWind's default is 3/16 of device RAM. */
        const val RENDER_CACHE_BYTES = 32L * 1024 * 1024
    }
}
