package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/**
 * The two things you do from Home, then the Library, quieter. While an area downloads, the Library start
 * carries a thin blue rule of its progress ([download], 0 to 1), the one sign of it outside Offline maps.
 */
@Composable
fun HomeStarts(plan: () -> Unit, record: () -> Unit, library: () -> Unit, download: Float? = null) =
    if (DebugLooks.homeIslands) IslandStarts(plan, record, library, download) else RuledStarts(plan, record, library, download)

private fun Modifier.progress(download: Float?, inset: androidx.compose.ui.unit.Dp) = if (download == null) this else drawBehind {
    val h = 2.5.dp.toPx(); val x0 = inset.toPx(); val w = size.width - 2 * x0; val y = size.height - h - 5.dp.toPx()
    drawLine(Alidade.Line2, Offset(x0, y), Offset(x0 + w, y), h)
    drawLine(Alidade.Fix, Offset(x0, y), Offset(x0 + w * download.coerceIn(0f, 1f), y), h)
}

private fun libraryLabel(download: Float?) = if (download == null) "Library" else "Library, an area is downloading, ${(download * 100).toInt()}%"

private val StartWord = Type.title.copy(fontSize = 17.sp, lineHeight = 20.sp)

/**
 * Variant a. Words between graduations that hang from one hairline, like the ruler on the sheet's edge;
 * no boxes. Recording is marked by the ochre dot every recorder uses.
 */
@Composable
private fun RuledStarts(plan: () -> Unit, record: () -> Unit, library: () -> Unit, download: Float?) {
    val large = largeText()
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).drawBehind {
            val hair = 1.dp.toPx()
            drawLine(Alidade.Line, Offset(0f, hair / 2), Offset(size.width, hair / 2), hair)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RuledStart("Plan a route", Modifier.weight(1f).testTag("plan"), plan) { Icon(Icons.Route, null, tint = Alidade.Ink, modifier = Modifier.size(18.dp)) }
        RuledStart("Record a walk", Modifier.weight(1f).testTag("record"), record) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(9.dp).background(Alidade.Marker, CircleShape)) }
        }
        RuledStart("Library", Modifier.weight(if (large) 1f else 0.72f).testTag("library").progress(download, 10.dp)
            .semantics { contentDescription = libraryLabel(download) }, library, quiet = true)
    }
}

@Composable
private fun RuledStart(label: String, modifier: Modifier, onClick: () -> Unit, quiet: Boolean = false, glyph: (@Composable () -> Unit)? = null) {
    Row(
        modifier.heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick)
            .drawBehind { drawLine(Alidade.Ink, Offset(0f, 0f), Offset(0f, 10.dp.toPx()), 1.5.dp.toPx()) }
            .padding(start = 10.dp, top = 8.dp, end = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        glyph?.let { it(); Spacer(Modifier.width(7.dp)) }
        Text(label, style = if (quiet) StartWord.copy(color = Alidade.Ink2, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal) else StartWord,
            modifier = Modifier.weight(1f, fill = false))
        if (quiet) Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.padding(start = 2.dp).size(16.dp))
    }
}

/**
 * Variant b. Small islands like the compass and layers buttons, but flat: on the sheet they are paper on paper,
 * so a white face and a hairline edge set them off, as on the search field above, where a shadow would float them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IslandStarts(plan: () -> Unit, record: () -> Unit, library: () -> Unit, download: Float?) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Island("Plan a route", Modifier.testTag("plan"), plan) { Icon(Icons.Route, null, tint = Alidade.Ink, modifier = Modifier.size(19.dp)) }
        Island("Record a walk", Modifier.testTag("record"), record) {
            Box(Modifier.size(19.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(10.dp).background(Alidade.Marker, CircleShape)) }
        }
        Spacer(Modifier.weight(1f))
        // An icon alone, like the layers island: the books mark is what a library looks like everywhere.
        Island(null, Modifier.testTag("library").progress(download, 11.dp).semantics { contentDescription = libraryLabel(download) }, library) {
            Icon(Icons.Library, null, tint = Alidade.Ink, modifier = Modifier.size(20.dp))
        }
    }
}

private val IslandShape = RoundedCornerShape(12.dp)

@Composable
private fun Island(label: String?, modifier: Modifier, onClick: () -> Unit, glyph: @Composable () -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
            .background(Alidade.Paper, IslandShape).border(1.dp, Alidade.Ink.copy(alpha = 0.16f), IslandShape).clip(IslandShape)
            .clickable(role = Role.Button, onClick = onClick).then(modifier)
            .padding(start = if (label == null) 0.dp else 12.dp, end = if (label == null) 0.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        glyph()
        label?.let { Text(it, style = Type.label.copy(fontSize = 15.sp), modifier = Modifier.padding(start = 8.dp)) }
    }
}
