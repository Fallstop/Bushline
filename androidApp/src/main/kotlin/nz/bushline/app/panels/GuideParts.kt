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
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.GuidePhotos
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuideBlock
import nz.bushline.shared.doc.GuideEntry
import nz.bushline.shared.doc.GuideImage
import nz.bushline.shared.doc.GuidePhoto
import nz.bushline.shared.doc.GuideSection

/** The app's guide photo loader; null in previews and tests, where photos simply do not show. */
val LocalPhotos = staticCompositionLocalOf<GuidePhotos?> { null }

/** Reading a place's guide record: the guide has none, it is being read, it could not be read, or here it is. */
sealed interface GuideRead {
    data object None : GuideRead
    data object Loading : GuideRead
    data object Failed : GuideRead
    data class Ready(val entry: GuideEntry) : GuideRead
}

val GuideRead.entry: GuideEntry? get() = (this as? GuideRead.Ready)?.entry

/** [id]'s full guide record, read off the main thread. */
@Composable
fun rememberGuideEntry(guide: DocGuide?, id: String): State<GuideRead> {
    val has = guide?.has(id) == true
    return produceState(if (has) GuideRead.Loading else GuideRead.None, guide, id) {
        if (guide == null || !has) { value = GuideRead.None; return@produceState }
        value = GuideRead.Loading
        value = withContext(Dispatchers.IO) { runCatching { guide.entry(id) }.getOrNull() }?.let { GuideRead.Ready(it) } ?: GuideRead.Failed
    }
}

/** [image] decoded for [width]; null until it arrives, and for good if it cannot. */
@Composable
fun rememberPhoto(image: GuideImage?, width: Dp): State<Bitmap?> {
    val photos = LocalPhotos.current
    val px = with(LocalDensity.current) { width.roundToPx() }
    return produceState<Bitmap?>(null, image, px, photos) { value = image?.let { photos?.load(it, px) } }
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
        Text("Open on doc.govt.nz", style = Type.label, modifier = Modifier.weight(1f))
        Icon(Icons.External, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp))
    }
}

/** How old the guide is, once, at the foot of a page. */
@Composable
fun GuideAsOf(guide: DocGuide) = Note("DOC guide" + (guideDate(guide)?.let { " as of $it" } ?: "") + ".", Modifier.padding(bottom = 4.dp))

fun guideDate(guide: DocGuide): String? = guide.snapshotDate?.let { d ->
    runCatching { java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH).format(java.time.LocalDate.parse(d)) }.getOrNull()
}

/**
 * DOC's other facts as rows. One fact needs no heading of its own; the last row has no rule under it, since
 * DOC's sections below open with their own.
 */
@Composable
fun DetailRows(facts: List<Pair<String, String>>) {
    if (facts.isEmpty()) return
    if (facts.size > 1) Section("Details") else Spacer(Modifier.height(10.dp))
    facts.forEachIndexed { i, (k, v) -> Fact(k, v, divider = i != facts.lastIndex) }
}

/**
 * "Required" or "First come" when DOC says one of its two usual phrases; null when it says something
 * else, which then stays in the details in DOC's words.
 */
fun bookingWord(e: GuideEntry): String? {
    val text = e.detail("Bookings").joinToString(" ").trim()
    return when {
        text.isEmpty() -> e.bookable?.let { if (it) "Required" else "First come" }
        text.equals("Bookings required", ignoreCase = true) -> "Required"
        text.startsWith("Bookings not required", ignoreCase = true) -> "First come"
        else -> null
    }
}

/** The few facts worth a row that the header does not carry: bookings DOC words unusually, how far from the road, dogs. */
fun guideFacts(e: GuideEntry): List<Pair<String, String>> = listOfNotNull(
    e.detail("Bookings").joinToString(" ").ifBlank { null }?.takeIf { bookingWord(e) == null }?.let { "Bookings" to it },
    (e.roadEnd ?: e.detail("Walking time from nearest road").joinToString(" ").ifBlank { null })?.let { "From the road" to it },
    (e.dogs ?: e.detail("Dog access").joinToString(" ").ifBlank { null })?.let { "Dogs" to it },
)

/** A guide page's body below its header: alert, photos, words, facilities, facts and DOC's sections. */
@Composable
fun ColumnScope.GuideBody(e: GuideEntry, guide: DocGuide, facts: List<Pair<String, String>>, facilities: List<String>, alerts: Boolean = true) {
    if (alerts) GuideAlertsFor(guide, e.id, e.url)
    PhotoStrip(e.photos)
    Intro(e.intro)
    Facilities(facilities)
    DetailRows(facts)
    GuideSections(e)
    DocLink(e.url)
}

/**
 * DOC's facilities in plain words ([PlaceWords]), wrapped like a line of text, with a dot between two that
 * share a line and never at a line's start or end.
 */
@Composable
fun Facilities(facilities: List<String>) {
    val list = remember(facilities) { PlaceWords.facilities(facilities) }
    if (list.isEmpty()) return
    Section("Facilities")
    val style = Type.body.copy(color = Alidade.Ink, lineHeight = 22.sp)
    androidx.compose.ui.layout.Layout(
        content = {
            list.forEach { Text(it, style = style) }
            repeat(list.size - 1) {
                Text("·", style = style.copy(color = Alidade.Ink3), modifier = Modifier.padding(horizontal = 5.dp).clearAndSetSemantics {})
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val items = measurables.take(list.size).map { it.measure(loose) }
        val dots = measurables.drop(list.size).map { it.measure(loose) }
        val placed = ArrayList<Pair<androidx.compose.ui.layout.Placeable, androidx.compose.ui.unit.IntOffset>>()
        val lead = 3.dp.roundToPx()
        var x = 0; var y = 0; var line = 0
        items.forEachIndexed { i, item ->
            val dot = dots.getOrNull(i - 1)
            if (dot != null && x + dot.width + item.width <= width) {
                placed += dot to androidx.compose.ui.unit.IntOffset(x, y); x += dot.width
            } else if (i > 0) { y += line + lead; x = 0; line = 0 }
            placed += item to androidx.compose.ui.unit.IntOffset(x, y)
            x += item.width; line = maxOf(line, item.height)
        }
        layout(width, y + line) { placed.forEach { (p, at) -> p.place(at) } }
    }
}
