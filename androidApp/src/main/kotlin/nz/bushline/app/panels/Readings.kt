package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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

/**
 * One figure on a page's scale: [value] large, [label] under it in the ruler's monospace. [spoken] is
 * what TalkBack reads, label first. [warn] sets it in the accent's dark ink.
 */
data class Reading(val value: AnnotatedString, val label: String, val spoken: String, val warn: Boolean = false, val weight: Float = 1f) {
    constructor(value: String, label: String, spoken: String = "$label $value", warn: Boolean = false, weight: Float = 1f) :
        this(AnnotatedString(value), label, spoken, warn, weight)
}

/** "about 7½ h", with "about" set small so the figure keeps the eye. */
fun approx(value: String): AnnotatedString = buildAnnotatedString {
    val figure = value.removePrefix("about ")
    if (figure != value) withStyle(SpanStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal, color = Alidade.Ink2)) { append("about ") }
    append(figure)
}

private val ReadingLabel = Type.mono.copy(fontSize = 10.5.sp, lineHeight = 13.sp, color = Alidade.Ink3)

/**
 * The figures that decide a trip, ruled like the scale on the sheet's edge: a hairline with a major tick
 * hanging at the start of each figure. Columns share the width; large text wraps them two to a line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Readings(items: List<Reading>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    FlowRow(modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = if (largeText()) 2 else maxOf(items.size, 3)) {
        items.forEach { r ->
            val ink = if (r.warn) Alidade.MarkerInk else Alidade.Ink
            Column(
                Modifier.weight(r.weight).clearAndSetSemantics { contentDescription = r.spoken }
                    .drawBehind {
                        val hair = 1.dp.toPx()
                        drawLine(Alidade.Line, Offset(0f, hair / 2), Offset(size.width, hair / 2), hair)
                        drawLine(if (r.warn) Alidade.Marker else Alidade.Ink, Offset(0f, 0f), Offset(0f, 9.dp.toPx()), 1.5.dp.toPx())
                    }
                    .padding(start = 7.dp, top = 8.dp, end = 4.dp),
            ) {
                Text(r.value, style = Type.readout.copy(fontSize = 22.sp, lineHeight = 26.sp, color = ink), maxLines = 1, softWrap = false)
                Text(r.label, style = ReadingLabel, maxLines = 1)
            }
        }
    }
}

/** "1.30 km off track", after a dash like the dashed legs on the map, only when a route has some. */
@Composable
fun OffTrack(text: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(top = 8.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(width = 20.dp, height = 10.dp)) {
            drawLine(Alidade.MarkerInk, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
        }
        Text(text, style = Type.label.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(start = 8.dp))
    }
}
