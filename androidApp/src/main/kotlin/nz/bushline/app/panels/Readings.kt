package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type

/** A number on a page's header: [value] large, [label] in the ruler's monospace. [spoken] is read label first. */
data class Reading(val value: AnnotatedString, val label: String, val spoken: String)

/** "18.8 km" with the unit set small; "about 7½ h" with "about" small before the figure too. */
fun reading(text: String, label: String, spoken: String = "$label $text"): Reading {
    val about = text.startsWith("about ")
    val core = text.removePrefix("about ")
    val number = core.substringBeforeLast(' ')
    val unit = core.substringAfterLast(' ', "").takeIf { ' ' in core }
    val small = SpanStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Alidade.Ink2)
    return Reading(buildAnnotatedString {
        if (about) withStyle(small) { append("about ") }
        append(number)
        unit?.let { withStyle(small) { append(" $it") } }
    }, label, spoken)
}

private val Number = Type.readout.copy(fontSize = 24.sp, lineHeight = 28.sp)
private val Label = Type.mono.copy(fontSize = 10.5.sp, lineHeight = 13.sp, color = Alidade.Ink3)

/**
 * The numbers that decide a trip, on a grid of four columns (two at large text) shared by every page, so a
 * hut's two readings line up with a route's first two. The look is one of [DebugLooks.readings].
 */
@Composable
fun Readings(items: List<Reading>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val columns = if (largeText()) 2 else 4
    // 2 dp in, where a page title starts.
    Column(modifier.fillMaxWidth().padding(start = 2.dp, top = 12.dp)) {
        items.chunked(columns).forEachIndexed { row, cells ->
            if (row > 0) Spacer(Modifier.height(10.dp))
            when (DebugLooks.readings) {
                'b' -> GaugeRow(cells, columns)
                'c' -> PanelRow(cells, columns)
                else -> TypeRow(cells, columns)
            }
        }
    }
}

/** a. Type alone: even columns, the number over its label. */
@Composable
private fun TypeRow(cells: List<Reading>, columns: Int) = Row(Modifier.fillMaxWidth()) {
    repeat(columns) { i ->
        val r = cells.getOrNull(i)
        Column(Modifier.weight(1f).then(if (r != null) Modifier.spoken(r) else Modifier)) {
            if (r != null) { Text(r.value, style = Number, maxLines = 1, softWrap = false); Text(r.label, style = Label, maxLines = 1) }
        }
    }
}

/**
 * b. A gauge: one hairline the ruler's width with a major tick at each of the grid's equal divisions, each
 * number set on its tick the way the ruler's first label sits on 0. The ticks divide the width; they do not
 * measure the numbers.
 */
@Composable
private fun GaugeRow(cells: List<Reading>, columns: Int) = Row(
    Modifier.fillMaxWidth().drawBehind {
        val hair = 1.dp.toPx()
        drawLine(Alidade.Line, Offset(0f, hair / 2), Offset(size.width, hair / 2), hair)
        for (i in 0..columns) {
            val x = (size.width * i / columns).coerceIn(0.75.dp.toPx(), size.width - 0.75.dp.toPx())
            drawLine(Alidade.Ink, Offset(x, 0f), Offset(x, 9.dp.toPx()), 1.5.dp.toPx())
        }
    },
) {
    repeat(columns) { i ->
        val r = cells.getOrNull(i)
        Column(Modifier.weight(1f).padding(top = 12.dp).then(if (r != null) Modifier.spoken(r) else Modifier)) {
            if (r != null) { Text(r.value, style = Number, maxLines = 1, softWrap = false); Text(r.label, style = Label, maxLines = 1) }
        }
    }
}

/** c. A readout panel: the label over the number, cells parted by full-height hairlines. */
@Composable
private fun PanelRow(cells: List<Reading>, columns: Int) = Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
    repeat(columns) { i ->
        val r = cells.getOrNull(i)
        Row(Modifier.weight(1f).fillMaxHeight()) {
            if (i > 0 && r != null) Spacer(Modifier.width(1.dp).fillMaxHeight().drawBehind { drawRect(Alidade.Line) })
            Column(Modifier.padding(start = if (i > 0) 10.dp else 0.dp, top = 2.dp, bottom = 2.dp).then(if (r != null) Modifier.spoken(r) else Modifier)) {
                if (r != null) { Text(r.label, style = Label, maxLines = 1); Text(r.value, style = Number, maxLines = 1, softWrap = false) }
            }
        }
    }
}

private fun Modifier.spoken(r: Reading) = clearAndSetSemantics { contentDescription = r.spoken }

/** "1.30 km off track", after a dash like the dashed legs on the map, only when a route has some. */
@Composable
fun OffTrack(text: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(start = 2.dp, top = 10.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(width = 20.dp, height = 10.dp)) {
            drawLine(Alidade.MarkerInk, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
        }
        Text(text, style = Type.label.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(start = 8.dp))
    }
}
