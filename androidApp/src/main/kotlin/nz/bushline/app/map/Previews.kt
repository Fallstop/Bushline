package nz.bushline.app.map

import android.graphics.Bitmap
import android.graphics.PointF
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.shared.geo.LatLon

/**
 * What the live map knows that other screens need: its style (for previews) and a way to turn a
 * screen position into a place (for pinning an image). Set by MapHost, cleared when it goes.
 */
object MapBridge {
    val style = MutableStateFlow<String?>(null)
    /** The cached map may already be visible while the current release and its overlays are still loading. */
    val restyling = MutableStateFlow(false)
    @Volatile var fromScreen: ((PointF) -> LatLon)? = null
    /** One batched projection per frame, only when the user draws a boundary. */
    var project: ((DoubleArray, DoubleArray) -> Unit)? = null
    var projectionChanged: (() -> Unit)? = null
}

/**
 * The current view drawn in [basemap], so the layer choice shows real map rather than a swatch. Topo is the
 * exception: a snapshot cannot draw its custom layer, so it shows a [TopoSwatch].
 */
@Composable
fun BasemapPreview(basemap: Basemap, camera: CameraReadout?, widthDp: Int, heightDp: Int,
    renderer: PreviewRenderer, modifier: Modifier = Modifier, relief: Boolean = true) {
    if (basemap == Basemap.Topo) TopoSwatch(modifier) else Snapshot(basemap, camera, widthDp, heightDp, renderer, modifier, relief)
}

@Composable
private fun Snapshot(basemap: Basemap, camera: CameraReadout?, widthDp: Int, heightDp: Int,
    renderer: PreviewRenderer, modifier: Modifier, relief: Boolean) {
    val density = LocalDensity.current.density
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val json by MapBridge.style.collectAsState()
    val request = remember(basemap, json, camera?.screenCentre, camera?.zoom, relief, widthDp, heightDp, density, windowWidth) {
        val style = json
        if (style == null || camera == null || windowWidth <= 0) null
        else previewRequest(style, basemap, relief, camera, widthDp, heightDp, density, windowWidth)
    }
    var bitmap by remember(request) { mutableStateOf(request?.let { PreviewBitmaps[it] }) }
    androidx.compose.runtime.LaunchedEffect(request, renderer) {
        val key = request ?: return@LaunchedEffect
        if (bitmap != null) return@LaunchedEffect
        // Native construction must run on Main; let the page transition finish before doing it.
        kotlinx.coroutines.delay(400)
        bitmap = renderer.render(key)
    }
    val aerial = basemap == Basemap.Aerial
    Box(modifier.background(if (aerial) Alidade.Good.copy(alpha = .1f) else Alidade.Tint), contentAlignment = Alignment.Center) {
        val preview = bitmap
        if (preview != null) Image(preview.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        else Icon(if (aerial) Icons.Image else Icons.Map, null, Modifier.size(30.dp), tint = if (aerial) Alidade.Good else Alidade.Ink3)
    }
}
