package nz.bushline.app.panels

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch
import nz.bushline.app.map.MapCredits
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuidePhoto
import kotlin.math.roundToInt

/**
 * A light lightbox over the page: a translucent scrim with the map and sheet still showing, the photo
 * inset and rounded with its one-line credit under it, swiped between. Tapping outside, Back or a
 * swipe down closes it; tapping the credit shows the whole credit (docs/doc-guide.md "Showing credits").
 */
@Composable
fun PhotoViewer(photos: List<GuidePhoto>, start: Int, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // The scrim below is the only dimming: the window's own dim would double it.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val pager = rememberPagerState(start.coerceIn(0, photos.lastIndex)) { photos.size }
        var credit by remember { mutableStateOf(false) }
        LaunchedEffect(pager.currentPage) { credit = false }
        val drop = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val closeAt = with(LocalDensity.current) { 120.dp.toPx() }
        val fade = (1f - drop.value / (closeAt * 3)).coerceIn(0f, 1f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.78f * fade)).clickable(remember { MutableInteractionSource() }, null, onClick = onClose)) {
            BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                // One stage for every photo, as tall as the tallest fitted one, so swiping never moves the controls.
                val width = maxWidth - GUTTER * 2
                val most = maxHeight * 0.72f
                val stage = photos.maxOf { fitted(it, width, most).second } + CREDIT
                Column(
                    Modifier.offset { IntOffset(0, drop.value.roundToInt()) }
                        .draggable(rememberDraggableState { d -> scope.launch { drop.snapTo((drop.value + d).coerceAtLeast(0f)) } },
                            Orientation.Vertical, onDragStopped = { v -> if (drop.value > closeAt || v > 2_000f) onClose() else drop.animateTo(0f) }),
                ) {
                    Row(Modifier.fillMaxWidth().padding(start = GUTTER, end = GUTTER - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (photos.size > 1) "${pager.currentPage + 1} of ${photos.size}" else "", style = Type.small.copy(color = OnPhoto),
                            modifier = Modifier.weight(1f))
                        RoundIcon(Icons.Close, "Close photos", onClose, tint = Color.White, plain = true)
                    }
                    HorizontalPager(pager, Modifier.fillMaxWidth().height(stage), beyondViewportPageCount = 1) { page ->
                        Photo(photos[page], fitted(photos[page], width, most), openCredit = { credit = true })
                    }
                }
            }
            if (credit) Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { credit = false },
                contentAlignment = Alignment.BottomCenter) { Credit(photos[pager.currentPage]) }
        }
    }
}

private val GUTTER = 24.dp
private val CREDIT = 36.dp

/** The photo's size inside [width] by [most], keeping its shape. */
private fun fitted(p: GuidePhoto, width: Dp, most: Dp): Pair<Dp, Dp> {
    val ratio = (p.full ?: p.thumb)?.let { it.w.toFloat() / it.h } ?: 1.5f
    val w = if (width / ratio <= most) width else most * ratio
    return w to w / ratio
}

/** The photo, rounded, with its credit line directly under it; taps on it stay on it. */
@Composable
private fun Photo(p: GuidePhoto, size: Pair<Dp, Dp>, openCredit: () -> Unit) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    // The thumbnail is usually decoded already, so it holds the place while the full photo arrives.
    val thumb by rememberPhoto(p.thumb, 320.dp)
    val full by rememberPhoto(p.full, size.first)
    Column {
        Box(Modifier.size(size.first, size.second).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.08f))
            .clickable(remember { MutableInteractionSource() }, null) {}) {
            (full ?: thumb)?.let { Image(it.asImageBitmap(), p.alt ?: p.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        p.attribution?.let { line ->
            Text(line, style = Type.small.copy(color = OnPhoto), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = openCredit)
                    .semantics { contentDescription = "Photo credit: $line. Shows the full credit." }
                    .heightIn(min = 32.dp).padding(horizontal = 2.dp, vertical = 8.dp))
        }
    }
}

/** The full credit: title, author, licence and source page, each linked where DOC gives a link. */
@Composable
private fun Credit(p: GuidePhoto) {
    val uri = LocalUriHandler.current
    Column(
        Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {}
            .background(Alidade.Sheet, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .navigationBarsPadding().padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        p.title?.let { Text(it, style = Type.body.copy(color = Alidade.Ink)) }
        // The one-line credit names the licensor too ("Jo Bloggs / DOC"); the author alone would drop it.
        val who = p.attribution?.substringBeforeLast(" · ")?.ifBlank { null } ?: p.credit ?: p.licensor
        who?.let { Link("Photo: $it", p.creditUrl) { url -> uri.openUri(url) } }
        p.licence?.let { Link(MapCredits.licence(it), p.licenceUrl) { url -> uri.openUri(url) } }
        p.source?.let { Link("From doc.govt.nz", it) { url -> uri.openUri(url) } }
        Text("Resized and re-encoded by Bushline.", style = Type.small, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Link(text: String, url: String?, open: (String) -> Unit) {
    val style = if (url == null) Type.label.copy(color = Alidade.Ink2) else Type.label.copy(textDecoration = TextDecoration.Underline)
    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).then(
        if (url == null) Modifier else Modifier.clickable(role = Role.Button) { runCatching { open(url) } }), contentAlignment = Alignment.CenterStart) {
        Text(text, style = style)
    }
}

private val OnPhoto = Color.White.copy(alpha = 0.85f)
