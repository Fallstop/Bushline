package nz.bushline.app.shell

import androidx.core.net.toUri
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
import nz.bushline.app.library.ImagePin
import nz.bushline.app.theme.Alidade

/** The picked picture, held still and see-through over the visible map while it is lined up. */
@Composable
fun AlignOverlay(route: Route.Align.New, top: Dp, bottom: Dp, left: Dp) {
    val context = LocalContext.current
    var image by remember(route) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(route) {
        route.failed.value = false
        image = withContext(Dispatchers.IO) { ImagePin.preview(context, route.uri.toUri())?.asImageBitmap() }
        route.failed.value = image == null
    }
    DisposableEffect(route) { onDispose { route.preview.value = null } }
    val img = image ?: return
    Box(Modifier.fillMaxSize().padding(start = left + 16.dp, end = 16.dp, top = top + 8.dp, bottom = bottom + 8.dp), contentAlignment = Alignment.Center) {
        Image(img, null, Modifier.aspectRatio(img.width.toFloat() / img.height).alpha(0.6f).border(1.5.dp, Alidade.Marker)
            .onGloballyPositioned { route.preview.value = it.boundsInRoot().takeUnless { rect -> rect.isEmpty } })
    }
}
