package nz.bushline.app.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.offline.AreaUi
import nz.bushline.app.panels.AreaMark
import nz.bushline.app.panels.look
import nz.bushline.app.shell.Basemap
import nz.bushline.app.theme.Alidade
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import java.io.File
import kotlin.coroutines.resume

/**
 * A picture of an area: the plain map with hill shading, drawn once from what is on the phone with the ring on
 * top, and kept in the cache directory per area and map version.
 */
@Composable
fun AreaPicture(a: AreaUi, size: Dp) {
    val context = LocalContext.current.applicationContext
    val px = with(LocalDensity.current) { size.roundToPx() }
    val style by MapBridge.style.collectAsState()
    val key = a.installed?.let { "${a.id}-${it.release}-${a.record.ring.hashCode()}-$px-v" }
    var bitmap by remember(key) { mutableStateOf(key?.let { AreaPictures.memory[it] }) }
    LaunchedEffect(key, style) {
        val k = key ?: return@LaunchedEffect
        if (bitmap != null) return@LaunchedEffect
        bitmap = AreaPictures.get(context, k, a, px, style)
    }
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(size).clip(shape).border(1.dp, Alidade.Line, shape), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.size(size)) }
            ?: AreaMark(a.record.ring, look(a.job), size * 0.6f)
    }
}

internal object AreaPictures {
    val memory = LruCache<String, Bitmap>(24)
    private val lock = Mutex()

    suspend fun get(context: Context, key: String, a: AreaUi, px: Int, style: String?): Bitmap? = lock.withLock {
        memory[key]?.let { return it }
        val file = File(context.cacheDir, "area-pictures/$key.webp")
        withContext(Dispatchers.IO) { if (file.isFile) BitmapFactory.decodeFile(file.path) else null }?.let { memory.put(key, it); return it }
        val json = style ?: return null
        // The plain map with hill shading: at this size aerial photos of bush are a dark green square, while
        // relief, coast and rivers make a place recognisable. Topo cannot be drawn by a snapshot.
        val shown = withContext(Dispatchers.Default) { unlabelled(previewStyle(json, Basemap.Vector, relief = true)) }
        val picture = render(context, shown, a.record.ring, px) ?: return null
        memory.put(key, picture)
        withContext(Dispatchers.IO) {
            file.parentFile?.listFiles { f -> f.name.startsWith("${a.id}-") }?.forEach { it.delete() }
            file.parentFile?.mkdirs()
            runCatching { file.outputStream().use { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) } }
        }
        picture
    }

    /** Names would be unreadable at this size; the picture is the ground. */
    private fun unlabelled(style: String): String {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(style) as kotlinx.serialization.json.JsonObject
        val layers = (root.getValue("layers") as kotlinx.serialization.json.JsonArray).filter {
            (it as kotlinx.serialization.json.JsonObject)["type"]?.toString() != "\"symbol\""
        }
        return kotlinx.serialization.json.JsonObject(root + ("layers" to kotlinx.serialization.json.JsonArray(layers))).toString()
    }

    private suspend fun render(context: Context, style: String, ring: List<nz.bushline.shared.tileapi.Point>, px: Int): Bitmap? {
        val pad = 0.14
        val w = ring.minOf { it.lon }; val e = ring.maxOf { it.lon }; val s = ring.minOf { it.lat }; val n = ring.maxOf { it.lat }
        val dx = (e - w) * pad; val dy = (n - s) * pad
        val region = LatLngBounds.from(n + dy, e + dx, s - dy, w - dx)
        val density = context.resources.displayMetrics.density
        val size = (px / density).toInt().coerceAtLeast(16)
        val snapshotter = MapSnapshotter(context, MapSnapshotter.Options(size, size).withPixelRatio(density).withLogo(false)
            .withStyleBuilder(Style.Builder().fromJson(style)).withRegion(region))
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        return try {
            withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine<Bitmap?> { c ->
                    snapshotter.start({ shot ->
                        val bmp = shot.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                        val canvas = android.graphics.Canvas(bmp)
                        val path = android.graphics.Path()
                        ring.forEachIndexed { i, p ->
                            val q = shot.pixelForLatLng(LatLng(p.lat, p.lon))
                            if (i == 0) path.moveTo(q.x, q.y) else path.lineTo(q.x, q.y)
                        }
                        path.close()
                        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
                        canvas.drawPath(path, stroke.apply { color = android.graphics.Color.WHITE; strokeWidth = 3f * density; alpha = 150 })
                        canvas.drawPath(path, stroke.apply { color = Alidade.Ink.toArgb(); strokeWidth = 1.5f * density; alpha = 255 })
                        main.post { if (c.isActive) c.resume(bmp) }
                    }, { main.post { if (c.isActive) c.resume(null) } })
                }
            }
        } finally { snapshotter.cancel() }
    }
}
