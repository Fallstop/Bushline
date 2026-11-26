package nz.bushline.app.panels

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.GuidePhotos
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuideAlert
import nz.bushline.shared.doc.GuideBlock
import nz.bushline.shared.doc.GuideEntry
import nz.bushline.shared.doc.GuideImage
import nz.bushline.shared.doc.GuidePhoto
import nz.bushline.shared.doc.GuideSection

/** The app's guide photo loader; null in previews and tests, where photos simply do not show. */
val LocalPhotos = staticCompositionLocalOf<GuidePhotos?> { null }

/** [id]'s full guide record, read off the main thread; null while reading or when there is none. */
@Composable
fun rememberGuideEntry(guide: DocGuide?, id: String): State<GuideEntry?> = produceState<GuideEntry?>(null, guide, id) {
    value = guide?.takeIf { it.has(id) }?.let { g -> withContext(Dispatchers.IO) { runCatching { g.entry(id) }.getOrNull() } }
}

/** [image] decoded for [width]; null until it arrives, and for good if it cannot. */
@Composable
fun rememberPhoto(image: GuideImage?, width: Dp): State<Bitmap?> {
    val photos = LocalPhotos.current
    val px = with(LocalDensity.current) { width.roundToPx() }
    return produceState<Bitmap?>(null, image, px, photos) { value = image?.let { photos?.load(it, px) } }
}

/**
 * DOC's current alerts, closed to their headings: the one thing on a guide page tinted as a warning.
 * Opened, each shows DOC's words and when DOC reviewed it, and says how old this copy is.
 */
@Composable
fun AlertNote(alerts: List<GuideAlert>, asOf: String?) {
    if (alerts.isEmpty()) return
    var open by rememberSaveable(alerts.first().heading) { mutableStateOf(false) }
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Alidade.Warn)
            .clickable(role = Role.Button) { open = !open }.semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Alert, null, tint = Alidade.MarkerInk, modifier = Modifier.padding(top = 1.dp).size(17.dp))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                alerts.forEachIndexed { i, a ->
                    Text(a.heading, style = Type.body.copy(color = Alidade.MarkerInk, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                        modifier = Modifier.padding(top = if (i == 0) 0.dp else if (open) 14.dp else 4.dp))
                    if (open) Blocks(a.blocks, ink = Alidade.Ink2)
                    // DOC usually ends an alert with when it was last reviewed; the date is added only when it does not.
                    val date = a.date
                    if (open && date != null && a.blocks.none { date in it.text }) Text(date, style = Type.small, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Icon(Icons.Chevron, null, tint = Alidade.MarkerInk, modifier = Modifier.padding(top = 1.dp).size(16.dp).rotate(if (open) 0f else 180f))
        }
        if (open) Text("DOC alerts as of ${asOf ?: "the guide's date"}. Check doc.govt.nz for the latest.", style = Type.small,
            modifier = Modifier.padding(start = 27.dp, top = 10.dp))
    }
}

/** A row of thumbnails, no captions; tapping one opens the full-screen viewer there. A photo that fails is left out. */
@Composable
fun PhotoStrip(photos: List<GuidePhoto>) {
    if (photos.isEmpty()) return
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }
    val height = 112.dp
    LazyRow(Modifier.padding(top = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(photos) { i, p ->
            val thumb = p.thumb ?: return@itemsIndexed
            val width = height * (thumb.w.toFloat() / thumb.h).coerceIn(0.6f, 1.8f)
            val bitmap by rememberPhoto(thumb, width)
            Box(
                Modifier.size(width, height).clip(RoundedCornerShape(10.dp)).background(Alidade.Tint)
                    .clickable(role = Role.Image) { viewing = i }.semantics { contentDescription = p.alt ?: p.title ?: "Photo ${i + 1}" },
            ) {
                bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
    }
    viewing?.let { PhotoViewer(photos, it) { viewing = null } }
}

/** DOC's introduction, as a plain paragraph. */
@Composable
fun Intro(text: String?) {
    text ?: return
    Text(text, style = Type.body.copy(color = Alidade.Ink), modifier = Modifier.padding(top = 14.dp))
}

/** DOC's headings, paragraphs and list items, simply. */
@Composable
fun Blocks(blocks: List<GuideBlock>, ink: androidx.compose.ui.graphics.Color = Alidade.Ink2) {
    blocks.forEachIndexed { i, b ->
        when (b.kind) {
            GuideBlock.Kind.Heading -> Text(b.text, style = Type.label.copy(color = Alidade.Ink),
                modifier = Modifier.padding(top = if (i == 0) 2.dp else 12.dp))
            GuideBlock.Kind.Paragraph -> Text(b.text, style = Type.body.copy(color = ink), modifier = Modifier.padding(top = 6.dp))
            GuideBlock.Kind.Item -> Row(Modifier.padding(top = 4.dp)) {
                Text("•", style = Type.body.copy(color = Alidade.Ink3), modifier = Modifier.width(14.dp))
                Text(b.text, style = Type.body.copy(color = ink), modifier = Modifier.weight(1f))
            }
        }
    }
}

/** DOC's page sections, each closed until wanted; a page with no sections shows its text in one. */
@Composable
fun GuideSections(e: GuideEntry) {
    val sections = e.sections.ifEmpty { if (e.body.isEmpty()) emptyList() else listOf(GuideSection("More from DOC", e.body, false)) }
    // One list of DOC's sections, so only the first stands apart from what is above it.
    sections.forEachIndexed { i, s ->
        Disclosure(s.title, gap = if (i == 0) 20.dp else 0.dp) {
            Blocks(s.blocks)
            if (s.volatile) Text("Prices and bookings change. Check DOC before you book.", style = Type.small,
                modifier = Modifier.padding(top = 10.dp))
        }
    }
    if (sections.isNotEmpty()) HorizontalDivider(color = Alidade.Line2)
}

/** The page on doc.govt.nz: where bookings, fees and the latest news are, and the source of the text above. */
@Composable
fun DocLink(url: String?) {
    url ?: return
    val uri = LocalUriHandler.current
    Row(
        Modifier.padding(top = 6.dp).fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { runCatching { uri.openUri(url) } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Open on doc.govt.nz", style = Type.label)
            Text("Bookings, fees and the latest from DOC", style = Type.small)
        }
        Icon(Icons.External, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp))
    }
}

/** How old the guide is, once, at the foot of a page. */
@Composable
fun GuideAsOf(guide: DocGuide) = Note("DOC guide" + (guideDate(guide)?.let { " as of $it" } ?: "") + ".", Modifier.padding(bottom = 4.dp))

fun guideDate(guide: DocGuide): String? = guide.snapshotDate?.let { d ->
    runCatching { java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH).format(java.time.LocalDate.parse(d)) }.getOrNull()
}

/** The few facts worth a row, from DOC's own record: bookings, category, how far from the road, dogs. */
fun guideFacts(e: GuideEntry): List<Pair<String, String>> = listOfNotNull(
    (e.detail("Bookings").joinToString(" ").ifBlank { null } ?: e.bookable?.let { if (it) "Bookings required" else "No bookings" })
        ?.let { "Bookings" to it },
    e.category?.let { "Category" to it },
    (e.roadEnd ?: e.detail("Walking time from nearest road").joinToString(" ").ifBlank { null })?.let { "From the road" to it },
    (e.dogs ?: e.detail("Dog access").joinToString(" ").ifBlank { null })?.let { "Dogs" to it },
)

/** A guide page's body below its header: alert, photos, words, facilities, facts and DOC's sections. */
@Composable
fun ColumnScope.GuideBody(e: GuideEntry, guide: DocGuide, alerts: List<GuideAlert>, facts: List<Pair<String, String>>, facilities: List<String>) {
    AlertNote(alerts, guideDate(guide))
    PhotoStrip(e.photos)
    Intro(e.intro)
    Facilities(facilities)
    if (facts.isNotEmpty()) {
        Section("Details")
        facts.forEach { (k, v) -> Fact(k, v) }
    }
    GuideSections(e)
    DocLink(e.url)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun Facilities(facilities: List<String>) {
    if (facilities.isEmpty()) return
    Section("Facilities")
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        facilities.forEach { Flag(it) }
    }
}

