package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

/** One stretch of the storage rule: an area, the DOC data, or unfinished downloads. */
data class Stored(val bytes: Long, val ink: Color)

/** The rule's graduation: a major tick every [step] bytes (1, 2 or 5 × 10ⁿ), out to [range], the first major past the total. */
data class StorageScale(val step: Long, val range: Long) {
    companion object {
        fun of(total: Long, width: Float, minMajor: Float): StorageScale {
            val most = (width / minMajor).toInt().coerceAtLeast(1)
            var p = 1_000_000L
            while (true) {
                for (m in longArrayOf(1, 2, 5)) {
                    val step = m * p
                    val majors = (total.coerceAtLeast(1) + step - 1) / step
                    if (majors <= most) return StorageScale(step, majors * step)
                }
                p *= 10
            }
        }

        /** "0", "200 MB", "1 GB": whole numbers on the rule, as the scale ruler labels distance. */
        fun label(bytes: Long): String = when {
            bytes == 0L -> "0"
            bytes % 1_000_000_000L == 0L -> "${bytes / 1_000_000_000L} GB"
            bytes >= 1_000_000_000L -> "${bytes / 100_000_000L / 10.0} GB"
            else -> "${bytes / 1_000_000L} MB"
        }
    }
}

private val RuleLabel = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Alidade.Ink2)

/**
 * What Bushline keeps on the phone, measured on a rule graduated like the sheet's scale ruler: each area a
 * stretch in list order, then the DOC data and anything unfinished, with the free space said after it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageRule(parts: List<Stored>, free: Long, legend: List<Pair<Color, String>>) {
    val total = parts.sumOf { it.bytes }
    val measurer = rememberTextMeasurer()
    val spoken = "Bushline keeps ${Units.bytes(total)} on this phone. ${Units.bytes(free)} free. " + legend.joinToString(". ") { it.second }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics { contentDescription = spoken }) {
        Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            val scale = StorageScale.of(total, size.width, 64.dp.toPx())
            val perByte = size.width / scale.range.toFloat()
            val band = 12.dp.toPx(); val gap = 1.5.dp.toPx()
            var x = 0f
            parts.forEach { p ->
                val w = p.bytes * perByte
                if (w > 0) drawRect(p.ink, Offset(x, 0f), Size((w - gap).coerceAtLeast(1f), band))
                x += w
            }
            val top = band + 3.dp.toPx()
            drawLine(Alidade.Line, Offset(0f, top), Offset(size.width, top), 1.dp.toPx())
            val minor = scale.step / 5
            var b = 0L
            var lastRight = Float.NEGATIVE_INFINITY
            while (b <= scale.range) {
                val tx = (b * perByte).coerceIn(0.75f, size.width - 0.75f)
                val major = b % scale.step == 0L
                drawLine(if (major) Alidade.Ink else Alidade.Ink3, Offset(tx, top), Offset(tx, top + (if (major) 8 else 4).dp.toPx()),
                    (if (major) 1.5f else 1f).dp.toPx())
                if (major) {
                    val layout = measurer.measure(StorageScale.label(b), RuleLabel)
                    val left = (if (b == 0L) tx else tx - layout.size.width / 2).coerceIn(0f, size.width - layout.size.width)
                    if (left >= lastRight + 6.dp.toPx()) { drawText(layout, topLeft = Offset(left, top + 10.dp.toPx())); lastRight = left + layout.size.width }
                }
                b += minor
            }
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            legend.forEach { (ink, text) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(ink))
                    Text(text, style = Type.small, modifier = Modifier.padding(start = 5.dp))
                }
            }
            Text("${Units.bytes(free)} free", style = Type.small)
        }
    }
}
