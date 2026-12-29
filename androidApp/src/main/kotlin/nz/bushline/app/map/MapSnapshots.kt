package nz.bushline.app.map

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.Perf
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.coroutines.resume

/**
 * Each native snapshotter creates a thread and a Vulkan device. Cancelling a
 * snapshot clears its callback but does not stop that device. Creating another
 * while the first is working can block the UI thread inside nativeInitialize.
 * Share one across Layers and area thumbnails, including rapid page changes.
 */
internal object MapSnapshots {
    private val main = Handler(Looper.getMainLooper())
    private val queue = Mutex()
    // Renderer passes only applicationContext to MapLibre, never an activity or view.
    @SuppressLint("StaticFieldLeak")
    private var renderer: Renderer? = null
    private var discardAfterFrame = false
    private val expire = Runnable { trim() }

    // MapLibre 13.7.1's only native release hook. Its JNI finalizer exchanges
    // nativePtr for zero, so the later GC pass is a no-op. Only called on Main
    // after the completion callback returns or the request has been cancelled.
    private class Renderer(context: Context, options: Options, val scale: Float) : MapSnapshotter(context.applicationContext, options) {
        fun release() = super.finalize()
    }

    private fun release() {
        val old = renderer
        renderer = null
        if (old != null) Perf.span("snapshot.release") { old.release() }
    }

    fun trim() {
        main.removeCallbacks(expire)
        if (queue.isLocked) discardAfterFrame = true else release()
    }

    private suspend fun MapSnapshotter.picture(): MapSnapshot? = suspendCancellableCoroutine { continuation ->
        // The wrapper resets its callback after returning from ours.
        fun done(shot: MapSnapshot?) { main.post { if (continuation.isActive) continuation.resume(shot) } }
        start({ done(it) }, { done(null) })
    }

    suspend fun draw(
        context: Context, width: Int, height: Int, density: Float, style: String,
        camera: CameraPosition? = null, region: LatLngBounds? = null,
    ): MapSnapshot? = withContext(Dispatchers.Main.immediate) {
        require((camera == null) != (region == null))
        queue.withLock {
            currentCoroutineContext().ensureActive()
            main.removeCallbacks(expire)
            if (renderer?.scale != density) release()
            val used = renderer != null
            val snapshotter = renderer?.also { existing ->
                existing.setSize(width, height)
                if (camera != null) existing.setCameraPosition(camera) else existing.setRegion(region)
                existing.setStyleJson(style)
            } ?: run {
                val options = MapSnapshotter.Options(width, height).withPixelRatio(density).withLogo(false)
                    .withStyleBuilder(Style.Builder().fromJson(style))
                if (camera != null) options.withCameraPosition(camera) else options.withRegion(requireNotNull(region))
                Perf.span("snapshot.create") { Renderer(context, options, density) }.also { renderer = it }
            }
            var finished = false
            try {
                // Waiters are cancellable. Once native work starts, drain that
                // callback even if its card leaves composition. A late result
                // must never reach a different card bound to this renderer.
                withContext(NonCancellable) {
                    withTimeoutOrNull(10_000) {
                        // The drawing thread may still be at a last frame of the picture before, and its end would
                        // answer for this one. By any answer that thread has the new map, so the second is right.
                        val first = snapshotter.picture()
                        val shot = if (used && first != null) snapshotter.picture() else first
                        finished = true
                        shot
                    }
                }
            } finally {
                if (!finished) snapshotter.cancel()
                if (!finished || discardAfterFrame) release() else main.postDelayed(expire, 5_000)
                discardAfterFrame = false
            }
        }
    }
}
