package nz.bushline.app.photos

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import nz.bushline.app.panels.LocalPhotos
import nz.bushline.app.theme.Alidade
import nz.bushline.shared.doc.GuidePhoto

/** The strip as the viewer's door: where each visible thumbnail is, and scrolling one into view. */
private class StripDoor(private val list: LazyListState, private val scope: CoroutineScope) : PhotoDoor {
    val placed = mutableStateMapOf<Int, ThumbBounds>()

    override fun bounds(index: Int) = placed[index]

    override fun follow(index: Int) {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index }
        val inView = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset - info.afterContentPadding
        if (!inView) scope.launch { list.animateScrollToItem(index) }
    }
}

/**
 * A row of thumbnails with no captions, running to the screen's edges past the page's [margin]; tapping
 * one opens the viewer there. The one in front in the viewer stands aside, since the photo is its own.
 */
@Composable
fun PhotoStrip(photos: List<GuidePhoto>, margin: Dp = 16.dp) {
    if (photos.isEmpty()) return
    val viewer = LocalPhotoViewer.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val door = remember(list) { StripDoor(list, scope) }
    val height = 112.dp
    LazyRow(
        Modifier.padding(top = 14.dp).fillMaxWidth().layout { m, c ->
            val bleed = margin.roundToPx()
            val p = m.measure(c.copy(minWidth = c.maxWidth + bleed * 2, maxWidth = c.maxWidth + bleed * 2))
            layout(c.maxWidth, p.height) { p.place(-bleed, 0) }
        },
        state = list, contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(photos) { i, p ->
            val thumb = p.thumb ?: return@itemsIndexed
            val width = height * (thumb.w.toFloat() / thumb.h).coerceIn(0.6f, 1.8f)
            val loader = LocalPhotos.current
            val bitmap by produceState(loader?.peek(thumb, thumb.w), thumb, loader) { if (value == null) value = loader?.load(thumb, thumb.w) }
            DisposableEffect(i) { onDispose { door.placed.remove(i) } }
            Box(
                Modifier.size(width, height)
                    .onGloballyPositioned { door.placed[i] = ThumbBounds(Rect(it.positionInWindow(), it.size.toSize()), it.boundsInWindow()) }
                    .graphicsLayer { alpha = if (viewer?.isShowing(photos, i) == true) 0f else 1f }
                    .clip(RoundedCornerShape(THUMB_CORNER)).background(Alidade.Tint)
                    .clickable(role = Role.Image) { viewer?.open(photos, i, door) }
                    .semantics { contentDescription = p.alt ?: p.title ?: "Photo ${i + 1}" },
            ) {
                bitmap?.let { Image(remember(it) { it.asImageBitmap() }, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
    }
}
