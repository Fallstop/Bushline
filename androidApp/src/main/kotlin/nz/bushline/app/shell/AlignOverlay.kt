package nz.bushline.app.shell

import androidx.core.net.toUri
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.map.MapBridge
import nz.bushline.app.theme.Alidade

/** The picked picture, held still and see-through over the visible map while it is lined up. */
@Composable
fun AlignOverlay(uri: String, top: Dp, bottom: Dp) {
    val context = LocalContext.current
    var image by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri) {
        image = withContext(Dispatchers.IO) {
            runCatching {
                val u = uri.toUri()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
                context.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                    ?.asImageBitmap()
            }.getOrNull()
        }
    }
    DisposableEffect(uri) { onDispose { MapBridge.alignRect = null } }
    val img = image ?: return
    Box(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = top + 8.dp, bottom = bottom + 8.dp), contentAlignment = Alignment.Center) {
        Image(img, null, Modifier.aspectRatio(img.width.toFloat() / img.height).alpha(0.6f).border(1.5.dp, Alidade.Marker)
            .onGloballyPositioned { MapBridge.alignRect = it.boundsInRoot() })
    }
}
