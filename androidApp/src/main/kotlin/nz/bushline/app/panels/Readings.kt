package nz.bushline.app.panels

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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

/** "18.8 km" or "7½ h", with the unit set small beside the figure. */
fun reading(text: String, label: String, spoken: String = "$label $text"): Reading {
    val number = text.substringBeforeLast(' ')
    val unit = text.substringAfterLast(' ', "").takeIf { ' ' in text }
    return Reading(buildAnnotatedString {
        append(number)
        unit?.let { withStyle(SpanStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Alidade.Ink2)) { append(" $it") } }
    }, label, spoken)
}

private val Number = Type.readout.copy(fontSize = 24.sp, lineHeight = 28.sp)
private val Label = Type.mono.copy(fontSize = 10.5.sp, lineHeight = 13.sp, color = Alidade.Ink3)

/** Which page the numbers head: a place (hut, campsite) or a line (route, track, walk). */
enum class ReadingsKind { Place, Line }

/**
 * The numbers that decide a trip. A place's few numbers hang from a graduated rule ([Gauge]); a line's four
 * sit in a readout panel ([Panel]). Chosen here, by the kind of page, and nowhere else.
 */
@Composable
fun Readings(items: List<Reading>, kind: ReadingsKind, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    // 2 dp in, where a page title starts.
    val inset = modifier.fillMaxWidth().padding(start = 2.dp, top = 12.dp)
    when (kind) {
        ReadingsKind.Place -> Gauge(items, inset)
        ReadingsKind.Line -> Column(inset) {
            val columns = if (largeText()) 2 else 4
            items.chunked(columns).forEachIndexed { row, cells ->
                if (row > 0) Spacer(Modifier.height(10.dp))
                Panel(cells, columns)
            }
        }
    }
}

private val GRADUATION = 8.dp
private val GAP = 24.dp

/** Where the gauge's rows start and where each number hangs, from the last layout, for drawing. */
private class GaugeMarks { var rows: List<Int> = emptyList(); var majors: List<Offset> = emptyList() }

/**
 * A hairline graduated every [GRADUATION], like the ruler's minor ticks, with a major tick where each number
 * hangs. Each number starts on the first graduation at least [GAP] past the one before, so a two-digit count
 * takes the room it needs, not a quarter of the sheet. A number that would run off the edge starts a new rule.
 */
@Composable
private fun Gauge(items: List<Reading>, modifier: Modifier) {
    val marks = remember { GaugeMarks() }
    Layout(
        content = {
            items.forEach { r ->
                Column(Modifier.spoken(r)) { Text(r.value, style = Number, maxLines = 1, softWrap = false); Text(r.label, style = Label, maxLines = 1) }
            }
        },
        modifier = modifier.drawBehind {
            val hair = 1.dp.toPx()
            val step = GRADUATION.toPx()
            marks.rows.forEach { top ->
                val y = top + hair / 2
                drawLine(Alidade.Line, Offset(0f, y), Offset(size.width, y), hair)
                var x = 0.5.dp.toPx()
                while (x < size.width) { drawLine(Alidade.Ink3, Offset(x, top.toFloat()), Offset(x, top + 4.dp.toPx()), 1.dp.toPx()); x += step }
            }
            marks.majors.forEach { m ->
                val x = m.x + 0.75.dp.toPx()
                drawLine(Alidade.Ink, Offset(x, m.y), Offset(x, m.y + 9.dp.toPx()), 1.5.dp.toPx())
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val step = GRADUATION.roundToPx(); val gap = GAP.roundToPx(); val drop = 12.dp.roundToPx(); val rowGap = 10.dp.roundToPx()
        val placeables = measurables.map { it.measure(Constraints(maxWidth = width)) }
        val at = ArrayList<IntOffset>(); val rows = mutableListOf(0)
        var x = 0; var y = 0; var rowHeight = 0
        placeables.forEach { p ->
            if (x > 0 && x + p.width > width) { y += drop + rowHeight + rowGap; rows += y; x = 0; rowHeight = 0 }
            at += IntOffset(x, y + drop)
            rowHeight = maxOf(rowHeight, p.height)
            x = (x + p.width + gap + step - 1) / step * step
        }
        marks.rows = rows
        marks.majors = at.map { Offset(it.x.toFloat(), (it.y - drop).toFloat()) }
        layout(width, y + drop + rowHeight) { placeables.forEachIndexed { i, p -> p.place(at[i]) } }
    }
}

/** A readout panel: the label over the number, cells parted by full-height hairlines, on an even grid. */
@Composable
private fun Panel(cells: List<Reading>, columns: Int) = Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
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

/** "1.10 km with no track": said only when a route has a real trackless stretch, as information, not alarm. */
@Composable
fun Trackless(text: String, modifier: Modifier = Modifier) =
    Text(text, style = Type.body.copy(color = Alidade.MarkerInk), modifier = modifier.padding(start = 2.dp, top = 10.dp))
