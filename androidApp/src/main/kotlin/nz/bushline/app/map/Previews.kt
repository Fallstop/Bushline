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
import java.io.File

/**
 * What the live map knows that other screens need: its style (for previews) and a way to turn a
 * screen position into a place (for pinning an image). Set by MapHost, cleared when it goes.
 */
object MapBridge {
    val style = MutableStateFlow<String?>(null)
    @Volatile var fromScreen: ((PointF) -> LatLon)? = null
    @Volatile var localImagery: Pair<File, Int>? = null
    /** Root-coordinate bounds of the image being lined up, written by its overlay. */
    @Volatile var alignRect: Rect? = null
}

/** The current view drawn in [basemap], so the layer choice shows real map rather than a swatch. */
@Composable
fun BasemapPreview(basemap: Basemap, camera: CameraReadout?, widthDp: Int, heightDp: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val json by MapBridge.style.collectAsState()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    // Rounded so small pans don't re-render; previews are glances, not instruments.
    val key = camera?.let { Triple((it.target.lat * 200).toInt(), (it.target.lon * 200).toInt(), it.zoom.toInt()) }
    DisposableEffect(basemap, json, key) {
        val style = json?.let { forBasemap(it, basemap) }
        val cam = camera
        val snapshotter = if (style != null && cam != null) MapSnapshotter(context,
            MapSnapshotter.Options(widthDp, heightDp).withPixelRatio(density).withLogo(false)
                .withStyleBuilder(Style.Builder().fromJson(style))
                .withCameraPosition(CameraPosition.Builder().target(LatLng(cam.target.lat, cam.target.lon)).zoom(cam.zoom - 1.0).build()),
        ) else null
        snapshotter?.start({ bitmap = it.bitmap }, { })
        onDispose { snapshotter?.cancel() }
    }
    Box(modifier.background(Alidade.Line2)) {
        bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
    }
}

/** The live style with only [basemap]'s layers visible, plus local imagery when the style lacks it. */
private fun forBasemap(style: String, basemap: Basemap): String {
    val root = Json.parseToJsonElement(style).jsonObject
    val sources = (root["sources"] as JsonObject).toMutableMap()
    val layers = (root["layers"] as JsonArray).map { it.jsonObject }.toMutableList()
    val local = MapBridge.localImagery
    if ("imagery" !in sources && local != null) {
        sources["imagery"] = JsonObject(mapOf("type" to JsonPrimitive("raster"), "url" to JsonPrimitive(AlidadeStyle.pmtiles(local.first)),
            "tileSize" to JsonPrimitive(local.second)))
        val at = layers.indexOfFirst { (it["id"] as? JsonPrimitive)?.content == AlidadeStyle.IMAGERY_BELOW }.coerceAtLeast(0)
        layers.add(at, Json.parseToJsonElement("""{"id":"imagery-raster","type":"raster","source":"imagery"}""").jsonObject)
    }
    val shown = layers.map { l ->
        val id = (l["id"] as JsonPrimitive).content
        val visible = AlidadeStyle.isVisible(id, basemap, Overlays()) && !id.startsWith("doc-") && !id.startsWith("position")
        val layout = ((l["layout"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()).apply { put("visibility", JsonPrimitive(if (visible) "visible" else "none")) }
        JsonObject(l + ("layout" to JsonObject(layout)))
    }
    return JsonObject(root + mapOf("sources" to JsonObject(sources), "layers" to JsonArray(shown))).toString()
}
