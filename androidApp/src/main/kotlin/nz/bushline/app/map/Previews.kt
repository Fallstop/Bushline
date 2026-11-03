package nz.bushline.app.map

import android.graphics.Bitmap
import android.graphics.PointF
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Overlays
import nz.bushline.app.theme.Alidade
import nz.bushline.shared.geo.LatLon
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter

/**
 * What the live map knows that other screens need: its style (for previews) and a way to turn a
 * screen position into a place (for pinning an image). Set by MapHost, cleared when it goes.
 */
object MapBridge {
    val style = MutableStateFlow<String?>(null)
    /** True from the moment the map starts building a style until it has loaded with its DOC sources set. */
    val restyling = MutableStateFlow(false)
    @Volatile var fromScreen: ((PointF) -> LatLon)? = null
    /** Root-coordinate bounds of the image being lined up, written by its overlay. */
    @Volatile var alignRect: Rect? = null
}

/** The current view drawn in [basemap], so the layer choice shows real map rather than a swatch. */
@Composable
fun BasemapPreview(basemap: Basemap, camera: CameraReadout?, widthDp: Int, heightDp: Int, modifier: Modifier = Modifier, relief: Boolean = true) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    // Zoomed out by the width ratio, so the small preview shows as much as the map does.
    val zoomOut = kotlin.math.log2(LocalWindowInfo.current.containerSize.width / density / widthDp.toDouble()).coerceAtLeast(0.0)
    val json by MapBridge.style.collectAsState()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    // Rounded so small pans don't re-render; previews are glances, not instruments.
    val key = camera?.let { Triple((it.target.lat * 200).toInt(), (it.target.lon * 200).toInt(), it.zoom.toInt()) }
    DisposableEffect(basemap, json, key, relief) {
        val style = json?.let { forBasemap(it, basemap, relief) }
        val cam = camera
        val snapshotter = if (style != null && cam != null) MapSnapshotter(context,
            MapSnapshotter.Options(widthDp, heightDp).withPixelRatio(density).withLogo(false)
                .withStyleBuilder(Style.Builder().fromJson(style))
                .withCameraPosition(CameraPosition.Builder().target(LatLng(cam.target.lat, cam.target.lon)).zoom((cam.zoom - zoomOut).coerceAtLeast(0.0)).build()),
        ) else null
        snapshotter?.start({ bitmap = it.bitmap }, { e -> android.util.Log.w("BasemapPreview", "$basemap preview failed: $e") })
        onDispose { snapshotter?.cancel() }
    }
    Box(modifier.background(Alidade.Line2)) {
        bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
    }
}

/** The live style with only [basemap]'s layers visible. */
private fun forBasemap(style: String, basemap: Basemap, relief: Boolean): String {
    val root = Json.parseToJsonElement(style).jsonObject
    val layers = (root["layers"] as JsonArray).map { it.jsonObject }
    val shown = layers.map { l ->
        val id = (l["id"] as JsonPrimitive).content
        val visible = AlidadeStyle.isVisible(id, basemap, Overlays(hillshade = relief)) && !id.startsWith("doc-") && !id.startsWith("position")
        val layout = ((l["layout"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()).apply { put("visibility", JsonPrimitive(if (visible) "visible" else "none")) }
        JsonObject(l + ("layout" to JsonObject(layout)))
    }
    return JsonObject(root + ("layers" to JsonArray(shown))).toString()
}
