package nz.bushline.app.map

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.shell.Basemap
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.coroutines.resume

internal data class PreviewRequest(
    val style: String, val basemap: Basemap, val relief: Boolean,
    val latitude: Int, val longitude: Int, val zoom: Int,
    val width: Int, val height: Int, val density: Float, val windowWidth: Int,
)

@Composable
fun rememberPreviewRenderer(): PreviewRenderer {
    val context = LocalContext.current.applicationContext
    val renderer = remember(context) { PreviewRenderer(context) }
    DisposableEffect(renderer) {
        PreviewBitmaps.attach(context)
        onDispose { renderer.close() }
    }
    return renderer
}

/** A single renderer serves the three cards; previews never compete with each other for tiles or GL. */
class PreviewRenderer internal constructor(private val context: Context) {
    private val lock = Mutex()
    private val styles = PreviewStyles()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var native: MapSnapshotter? = null
    private var density: Float? = null
    private var closed = false

    internal suspend fun render(request: PreviewRequest): Bitmap? = lock.withLock {
        if (closed) return@withLock null
        PreviewBitmaps[request]?.let { return@withLock it }
        val style = withContext(Dispatchers.Default) { styles.get(request.style, request.basemap, request.relief) }
        if (closed) return@withLock null
        val zoomOut = kotlin.math.log2(request.windowWidth / request.density / request.width.toDouble()).coerceAtLeast(0.0)
        val camera = CameraPosition.Builder().target(LatLng(request.latitude / 1_000_000.0, request.longitude / 1_000_000.0))
            .zoom((request.zoom / 1_000.0 - zoomOut).coerceAtLeast(0.0)).build()
        if (density != request.density) { native?.cancel(); native = null }
        val snapshotter = native?.also {
            it.setSize(request.width, request.height)
            it.setCameraPosition(camera)
            it.setStyleJson(style)
        } ?: MapSnapshotter(context, MapSnapshotter.Options(request.width, request.height)
            .withPixelRatio(request.density).withLogo(false)
            .withStyleBuilder(Style.Builder().fromJson(style)).withCameraPosition(camera)).also {
            native = it
            density = request.density
        }
        var completed = false
        try {
            // Missing or slow tiles must not starve the other basemaps forever.
            withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine<Bitmap?> { continuation ->
                    snapshotter.start({ result ->
                        // MapSnapshotter resets its callback after invoking us. Resume after that reset.
                        main.post { if (continuation.isActive) continuation.resume(result.bitmap) }
                    }, { error ->
                        android.util.Log.w("BasemapPreview", "${request.basemap} preview failed: $error")
                        main.post { if (continuation.isActive) continuation.resume(null) }
                    })
                }
            }?.also { completed = true; PreviewBitmaps.put(request, it) }
        } finally {
            snapshotter.cancel()
            // A cancelled native run may already have posted a callback; never give it a new request.
            if (!completed) native = null
        }
    }

    internal fun close() {
        closed = true
        native?.cancel()
        native = null
    }
}
