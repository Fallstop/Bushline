package nz.bushline.app.photos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapCredits
import nz.bushline.app.panels.DebugLooks
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** The viewer's colours: [Ink] black like a phone's gallery, or [Paper] in the app's own sheet tone. */
internal data class PhotoLook(
    val backdrop: Color, val ink: Color, val ink2: Color, val button: Color, val panel: Color, val empty: Color, val lightBars: Boolean,
) {
    companion object {
        val Ink = PhotoLook(Color.Black, Color.White, Color.White.copy(alpha = 0.78f), Color.Black.copy(alpha = 0.42f),
            Color(0xFF15120F).copy(alpha = 0.94f), Color(0xFF1E1B18), lightBars = false)
        val Paper = PhotoLook(Alidade.Sheet, Alidade.Ink, Alidade.Ink2, Alidade.Button, Alidade.Sheet, Alidade.Tint, lightBars = true)
        val current: PhotoLook get() = if (DebugLooks.photoPaper) Paper else Ink
    }
}

/**
 * The counter and Close along the top, the photo's one-line credit along the bottom, each over a faint wash
 * of the backdrop so they read on any photo. [fade] is read while drawing, so a drag fades them per frame.
 */
@Composable
internal fun BoxScope.PhotoChrome(
    look: PhotoLook, visible: Boolean, fade: () -> Float, index: Int, count: Int, credit: String?, onCredit: () -> Unit, onClose: () -> Unit,
) {
    val faded = Modifier.graphicsLayer { alpha = fade() }
    AnimatedVisibility(visible, Modifier.align(Alignment.TopCenter).then(faded), enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(look.backdrop.copy(alpha = 0.5f), Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (count > 1) "${index + 1} of $count" else "", style = Type.number.copy(color = look.ink),
                modifier = Modifier.weight(1f).semantics { heading(); if (count > 1) contentDescription = "Photo ${index + 1} of $count" })
            CloseButton(look, onClose)
        }
    }
    AnimatedVisibility(visible && credit != null, Modifier.align(Alignment.BottomStart).then(faded), enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, look.backdrop.copy(alpha = 0.5f))))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 4.dp),
        ) {
            Text(credit.orEmpty(), style = Type.small.copy(color = look.ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onCredit)
                    .semantics { contentDescription = "Photo credit: ${credit.orEmpty()}. Shows the full credit." }
                    .heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 12.dp))
        }
    }
}

@Composable
private fun CloseButton(look: PhotoLook, onClose: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Close photos" },
    contentAlignment = Alignment.Center,
) {
    Box(Modifier.size(40.dp).background(look.button, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Close, null, tint = look.ink, modifier = Modifier.size(19.dp))
    }
}

/** The full credit, risen from the bottom edge: title, author, licence and source, each linked where DOC gives a link. */
@Composable
internal fun BoxScope.FullCredit(look: PhotoLook, open: Boolean, photo: nz.bushline.shared.doc.GuidePhoto) {
    AnimatedVisibility(open, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        val uri = LocalUriHandler.current
        val go = { url: String -> runCatching { uri.openUri(url) }; Unit }
        Column(
            Modifier.fillMaxWidth().background(look.panel, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                // Taps on the panel stay on it; a tap on the photo or Back puts it away.
                .pointerInput(Unit) { detectTapGestures {} }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            photo.title?.let { Text(it, style = Type.body.copy(color = look.ink), modifier = Modifier.padding(bottom = 6.dp)) }
            // The one-line credit names the licensor too ("Jo Bloggs / DOC"); the author alone would drop it.
            val who = photo.attribution?.substringBeforeLast(" · ")?.ifBlank { null } ?: photo.credit ?: photo.licensor
            FlowRow(verticalArrangement = Arrangement.Center) {
                who?.let { Link(look, "Photo: $it", photo.creditUrl, go) }
                if (who != null && photo.licence != null) Text(" · ", style = Type.body.copy(color = look.ink2), modifier = Modifier.align(Alignment.CenterVertically).clearAndSetSemantics {})
                photo.licence?.let { Link(look, MapCredits.licence(it), photo.licenceUrl, go) }
            }
            photo.source?.let { Link(look, "From doc.govt.nz", it, go) }
        }
    }
}

@Composable
private fun Link(look: PhotoLook, text: String, url: String?, go: (String) -> Unit) {
    val style = if (url == null) Type.body.copy(color = look.ink2) else Type.body.copy(color = look.ink, textDecoration = TextDecoration.Underline)
    Box(Modifier.heightIn(min = 40.dp).then(if (url == null) Modifier else Modifier.clickable(role = Role.Button) { go(url) }),
        contentAlignment = Alignment.CenterStart) { Text(text, style = style) }
}
