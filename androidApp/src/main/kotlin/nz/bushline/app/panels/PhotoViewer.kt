package nz.bushline.app.panels

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import nz.bushline.app.map.MapCredits
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuidePhoto

/**
 * Full-screen photos on black, swiped between. The only text over a photo is its one-line credit in a
 * corner; tapping that shows the whole credit, each part linked (docs/doc-guide.md "Showing credits").
 */
@Composable
fun PhotoViewer(photos: List<GuidePhoto>, start: Int, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(start.coerceIn(0, photos.lastIndex)) { photos.size }
        var credit by remember { mutableStateOf(false) }
        LaunchedEffect(pager.currentPage) { credit = false }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page -> Photo(photos[page]) }
            val p = photos[pager.currentPage]
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (photos.size > 1) Text("${pager.currentPage + 1} of ${photos.size}", style = Type.meta.copy(color = OnPhoto),
                    modifier = Modifier.padding(start = 10.dp).weight(1f))
                else Box(Modifier.weight(1f))
                RoundIcon(Icons.Close, "Close photos", onClose, tint = Color.White, plain = true)
            }
            p.attribution?.let { line ->
                Text(line, style = Type.small.copy(color = OnPhoto), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(8.dp)
                        .clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button) { credit = true }
                        .semantics { contentDescription = "Photo credit: $line. Shows the full credit." }
                        .heightIn(min = 32.dp).padding(horizontal = 8.dp, vertical = 8.dp))
            }
            if (credit) Box(
                Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { credit = false },
                contentAlignment = Alignment.BottomCenter,
            ) { Credit(p) }
        }
    }
}

@Composable
private fun Photo(p: GuidePhoto) = BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    // The thumbnail is usually decoded already, so it holds the place while the full photo arrives.
    val thumb by rememberPhoto(p.thumb, 320.dp)
    val full by rememberPhoto(p.full, maxWidth)
    (full ?: thumb)?.let {
        Image(it.asImageBitmap(), p.alt ?: p.title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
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
