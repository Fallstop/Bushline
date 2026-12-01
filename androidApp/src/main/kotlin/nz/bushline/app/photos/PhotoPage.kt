package nz.bushline.app.photos

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import nz.bushline.app.doc.GuidePhotos
import nz.bushline.app.panels.LocalPhotos
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuideImage
import nz.bushline.shared.doc.GuidePhoto
import kotlin.math.min
import kotlin.math.roundToInt

/** A full photo's decode: on its way, here, or not to be had; [None] when DOC gave no full-size copy. */
private sealed interface Full {
    data object Loading : Full
    data object None : Full
    data object Failed : Full
    data class Ready(val bitmap: Bitmap) : Full
}

/** Each full photo is decoded once at its own pixels (1,200 px at most in the guide) unless that passes this. */
private const val FULL_BUDGET = 8L * 1024 * 1024

internal fun fullWidth(image: GuideImage) = PhotoMaths.decodeWidth(image.w, image.h, FULL_BUDGET)

/** The best copy of [p] already decoded in memory, for the flight to and from its thumbnail. */
internal fun GuidePhotos?.best(p: GuidePhoto): Bitmap? =
    this?.let { photos -> p.full?.let { photos.peek(it, fullWidth(it)) } ?: p.thumb?.let { photos.peek(it, it.w) } }

/** The shape the viewer gives [p]: its full copy's, else its thumbnail's. */
internal fun shapeOf(p: GuidePhoto): Size = (p.full ?: p.thumb)?.let { Size(it.w.toFloat(), it.h.toFloat()) } ?: Size(3f, 2f)

/** A zoom state whose limits follow the photo's fitted scale ([PhotoMaths.zoom]). */
@Composable
internal fun rememberPhotoZoom(): ZoomableState = rememberZoomableState(zoomSpec = remember {
    DynamicZoomSpec { inputs ->
        val fit = if (inputs.unscaledContentSize.width > 0f) inputs.scaledContentBounds.width / inputs.unscaledContentSize.width else 1f
        ZoomSpec(maxZoomFactor = PhotoMaths.zoom(fit).max)
    }
})

/**
 * One photo, fitted to the screen and zoomable. The thumbnail holds its place, at the full photo's size, until
 * the full photo arrives and fades in over it, so nothing moves. A photo that cannot be had says so in one line.
 */
@Composable
internal fun PhotoPage(
    photo: GuidePhoto, look: PhotoLook, zoom: ZoomableState, label: String, actions: List<CustomAccessibilityAction>, onTap: () -> Unit,
) = Box(Modifier.fillMaxSize()) {
    val photos = LocalPhotos.current
    var attempt by remember { mutableIntStateOf(0) }
    val thumb by produceState(photo.thumb?.let { photos?.peek(it, it.w) }, photo.thumb, photos, attempt) {
        if (value == null) value = photo.thumb?.let { photos?.load(it, it.w) }
    }
    val initial = remember(photo) { photo.full?.let { f -> photos?.peek(f, fullWidth(f)) } }
    val full by produceState(if (photo.full == null) Full.None else initial?.let { Full.Ready(it) } ?: Full.Loading, photo.full, photos, attempt) {
        val f = photo.full ?: return@produceState
        if (value is Full.Ready) return@produceState
        value = Full.Loading
        value = photos?.load(f, fullWidth(f))?.let { Full.Ready(it) } ?: Full.Failed
    }
    val reveal = remember(photo) { Animatable(if (initial != null) 1f else 0f) }
    LaunchedEffect(full) { if (full is Full.Ready && reveal.value < 1f) reveal.animateTo(1f, tween(if (thumb == null) 120 else 240)) }

    val shape = shapeOf(photo)
    LaunchedEffect(shape) { zoom.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(shape)) }
    var box by remember { mutableStateOf(Size.Zero) }
    val doubleTap = remember(zoom) {
        DoubleClickToZoomListener { state, centroid ->
            val fit = if (box.isEmpty()) 1f else min(box.width / shape.width, box.height / shape.height)
            if ((state.zoomFraction ?: 0f) > 0.01f) state.resetZoom() else state.zoomTo(PhotoMaths.zoom(fit).doubleTap, centroid)
        }
    }
    val thumbImage = remember(thumb) { thumb?.asImageBitmap() }
    val fullImage = remember(full) { (full as? Full.Ready)?.bitmap?.asImageBitmap() }
    Spacer(
        Modifier.fillMaxSize().onSizeChanged { box = it.toSize() }
            .semantics { contentDescription = label; role = Role.Image; customActions = actions }
            .zoomable(zoom, onClick = { onTap() }, onDoubleClick = doubleTap)
            .drawBehind {
                val at = PhotoMaths.fit(shape, Rect(Offset.Zero, size))
                val r = reveal.value
                if (thumbImage == null && (fullImage == null || r < 1f)) drawRect(look.empty, at.topLeft, at.size)
                if (thumbImage != null && (fullImage == null || r < 1f)) photo(thumbImage, at)
                if (fullImage != null) photo(fullImage, at, r)
            },
    )
    if (full == Full.Failed) Unavailable(look, thumb != null) { attempt++ }
}

/** [image] stretched into [at], which already has its shape. */
internal fun DrawScope.photo(image: ImageBitmap, at: Rect, alpha: Float = 1f) = drawImage(
    image, dstOffset = IntOffset(at.left.roundToInt(), at.top.roundToInt()),
    dstSize = IntSize(at.width.roundToInt().coerceAtLeast(1), at.height.roundToInt().coerceAtLeast(1)), alpha = alpha,
)

/**
 * The full photo could not be had: one line saying why, which retries when tapped. Over the middle when
 * there is nothing to look at, else low on the screen, clear of the credit, over the small copy.
 */
@Composable
private fun BoxScope.Unavailable(look: PhotoLook, hasThumb: Boolean, retry: () -> Unit) {
    val context = LocalContext.current
    val offline = remember { !online(context) }
    val text = if (offline) "No signal" else "Photo didn't load"
    Row(
        Modifier.align(if (hasThumb) Alignment.BottomCenter else Alignment.Center)
            .then(if (hasThumb) Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 64.dp) else Modifier)
            .clip(RoundedCornerShape(20.dp)).background(look.button).clickable(role = Role.Button, onClickLabel = "Try again", onClick = retry)
            .heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.body.copy(color = look.ink))
        Text(" · ", style = Type.body.copy(color = look.ink2))
        Text("Try again", style = Type.label.copy(color = look.ink))
    }
}

private fun online(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
