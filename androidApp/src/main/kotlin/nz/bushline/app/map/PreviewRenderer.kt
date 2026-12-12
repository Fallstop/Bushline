package nz.bushline.app.map

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class PreviewRequest(
    val style: String, val basemap: Basemap, val relief: Boolean,
    val latitude: Int, val longitude: Int, val zoom: Int,
    val width: Int, val height: Int, val density: Float, val windowWidth: Int,
) {
    val renderZoom get() = previewZoom(zoom, width, density, windowWidth)
}

private fun previewZoom(zoom: Int, width: Int, density: Float, windowWidth: Int): Double =
    (zoom / 1_000.0 - log2(windowWidth / density / width.toDouble()).coerceAtLeast(0.0)).coerceAtLeast(0.0)

internal fun previewRequest(
    style: String, basemap: Basemap, relief: Boolean, camera: CameraReadout,
    width: Int, height: Int, density: Float, windowWidth: Int,
): PreviewRequest {
    // Opening a sheet moves the padded target but leaves the actual map still.
    // Discard projection roundoff on a quarter-pixel grid at thumbnail scale.
    val centre = camera.screenCentre
    val zoom = (camera.zoom * 1_000).roundToInt()
    val step = 360e6 / (4 * 512 * density * 2.0.pow(previewZoom(zoom, width, density, windowWidth)))
    fun snap(degrees: Double, grid: Double): Int {
        val unit = grid.coerceAtLeast(1.0)
        return ((degrees * 1e6 / unit).roundToInt() * unit).roundToInt()
    }
    val lat = snap(centre.lat, step * cos(Math.toRadians(centre.lat))).coerceIn(-85_051_129, 85_051_129)
    val lon = snap(centre.lon, step).coerceIn(-180_000_000, 180_000_000)
    return PreviewRequest(style, basemap, relief && basemap == Basemap.Vector, lat, lon, zoom, width, height, density, windowWidth)
}

@Composable
fun rememberPreviewRenderer(): PreviewRenderer {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        PreviewBitmaps.attach(context)
        PreviewRenderer(context)
    }
}

/** The sheet keeps parsed styles only. Native drawing is shared with offline thumbnails. */
class PreviewRenderer internal constructor(private val context: Context) {
    private val lock = Mutex()
    private val styles = PreviewStyles()
    internal suspend fun render(request: PreviewRequest): Bitmap? = lock.withLock {
        PreviewBitmaps[request]?.let { return@withLock it }
        val style = withContext(Dispatchers.Default) { styles.get(request.style, request.basemap, request.relief) }
        val camera = CameraPosition.Builder().target(LatLng(request.latitude / 1_000_000.0, request.longitude / 1_000_000.0))
            .zoom(request.renderZoom).build()
        MapSnapshots.draw(context, request.width, request.height, request.density, style, camera = camera)
            ?.bitmap?.also { PreviewBitmaps.put(request, it) }
    }
}
