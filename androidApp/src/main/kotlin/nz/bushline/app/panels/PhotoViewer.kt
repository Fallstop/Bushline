package nz.bushline.app.panels

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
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
 * Photos in a paper card over a light tint, the page and map still plain behind it: a counter and a
 * close button, the photo at card width, and its one-line credit under it, which opens the full credit
 * in place (docs/doc-guide.md "Showing credits"). Swiping sideways moves between photos; tapping
 * outside, Back or a swipe down closes it.
 */
@Composable
fun PhotoViewer(photos: List<GuidePhoto>, start: Int, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // The tint below is the only dimming: the window's own dim would darken the page far more.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val pager = rememberPagerState(start.coerceIn(0, photos.lastIndex)) { photos.size }
        var credit by remember { mutableStateOf(false) }
        LaunchedEffect(pager.currentPage) { credit = false }
        val drop = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val closeAt = with(LocalDensity.current) { 120.dp.toPx() }
        val fade = (1f - drop.value / (closeAt * 3)).coerceIn(0f, 1f)
        // The tint: a tap on it closes the card. TalkBack skips it, as the Close button and Back do the same.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f * fade)).clearAndSetSemantics {}
            .clickable(remember { MutableInteractionSource() }, null, onClick = onClose))
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
            val inner = maxWidth - (MARGIN + INSET) * 2
            val most = maxHeight * 0.6f
            Column(
                Modifier.padding(horizontal = MARGIN).fillMaxWidth().offset { IntOffset(0, drop.value.roundToInt()) }
                    .shadow(12.dp, CARD).background(Alidade.Sheet, CARD)
                    // Taps on the card stay on it, without making the whole card one silent button for TalkBack.
                    .pointerInput(Unit) { detectTapGestures {} }
                    .draggable(rememberDraggableState { d -> scope.launch { drop.snapTo((drop.value + d).coerceAtLeast(0f)) } },
                        Orientation.Vertical, onDragStopped = { v -> if (drop.value > closeAt || v > 2_000f) onClose() else drop.animateTo(0f) })
                    .padding(start = INSET, end = INSET, top = 4.dp, bottom = 6.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (photos.size > 1) "${pager.currentPage + 1} of ${photos.size}" else "", style = Type.label.copy(color = Alidade.Ink2),
                        modifier = Modifier.weight(1f))
                    RoundIcon(Icons.Close, "Close photos", onClose)
                }
                HorizontalPager(pager, Modifier.fillMaxWidth().padding(top = 4.dp), beyondViewportPageCount = 1, pageSpacing = INSET * 2) { page ->
                    Photo(photos[page], fitted(photos[page], inner, most), credit && page == pager.currentPage) { credit = !credit }
                }
            }
        }
    }
}

private val MARGIN = 16.dp
private val INSET = 8.dp
private val CARD = RoundedCornerShape(20.dp)

/** The photo's size at [width], no taller than [most], keeping its shape. */
private fun fitted(p: GuidePhoto, width: Dp, most: Dp): Pair<Dp, Dp> {
    val ratio = (p.full ?: p.thumb)?.let { it.w.toFloat() / it.h } ?: 1.5f
    val w = if (width / ratio <= most) width else most * ratio
    return w to w / ratio
}

/** The photo, rounded, then either its one-line credit or, once that is tapped, the full credit. */
@Composable
private fun Photo(p: GuidePhoto, size: Pair<Dp, Dp>, full: Boolean, toggle: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    // The thumbnail is usually decoded already, so it holds the place while the full photo arrives.
    val thumb by rememberPhoto(p.thumb, 320.dp)
    val image by rememberPhoto(p.full, size.first)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size.first, size.second).clip(RoundedCornerShape(14.dp)).background(Alidade.Tint)) {
            (image ?: thumb)?.let { Image(it.asImageBitmap(), p.alt ?: p.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
    }
    if (full) Credit(p, toggle)
    else p.attribution?.let { line ->
        Text(line, style = Type.body.copy(color = Alidade.Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp).fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = toggle)
                .semantics { contentDescription = "Photo credit: $line. Shows the full credit." }
                .heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 10.dp))
    }
}

/** The full credit: title, author, licence and source page, each linked where DOC gives a link. */
@Composable
private fun Credit(p: GuidePhoto, collapse: () -> Unit) = Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
    val uri = LocalUriHandler.current
    val open = { url: String -> runCatching { uri.openUri(url) }; Unit }
    p.title?.let {
        Text(it, style = Type.body.copy(color = Alidade.Ink), modifier = Modifier.clickable(role = Role.Button, onClick = collapse).padding(vertical = 4.dp))
    }
    // The one-line credit names the licensor too ("Jo Bloggs / DOC"); the author alone would drop it.
    val who = p.attribution?.substringBeforeLast(" · ")?.ifBlank { null } ?: p.credit ?: p.licensor
    Row(verticalAlignment = Alignment.CenterVertically) {
        who?.let { Link("Photo: $it", p.creditUrl, open) }
        if (who != null && p.licence != null) Text(" · ", style = Type.body.copy(color = Alidade.Ink2))
        p.licence?.let { Link(MapCredits.licence(it), p.licenceUrl, open) }
    }
    p.source?.let { Link("From doc.govt.nz", it, open) }
}

@Composable
private fun Link(text: String, url: String?, open: (String) -> Unit) {
    val style = if (url == null) Type.body.copy(color = Alidade.Ink2) else Type.body.copy(color = Alidade.Ink, textDecoration = TextDecoration.Underline)
    Box(Modifier.heightIn(min = 36.dp).then(if (url == null) Modifier else Modifier.clickable(role = Role.Button) { open(url) }),
        contentAlignment = Alignment.CenterStart) {
        Text(text, style = style)
    }
}
