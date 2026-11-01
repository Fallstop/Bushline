package nz.bushline.app.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.map.ScaleRuler
import kotlin.math.floor

private const val PX_PER_DEGREE = 3.2f

/**
 * The bezel's heading tape. The tape and its centre readout are the map's rotation (camera state,
 * true north). The magnetic compass, when on, is a separate labelled readout at the tape's right
 * edge: it is never drawn on the true-north scale, since no declination correction is applied.
 * Tapping the tape turns the compass on or off.
 */
@Composable
fun HeadingTape(bearing: Double, compass: Readout?, onToggleCompass: () -> Unit, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val deg = Geodesy.normalizeDegrees(bearing)
    Box(
        modifier.toggleable(value = compass != null, role = Role.Switch, onValueChange = { onToggleCompass() })
            .semantics(mergeDescendants = true) {
                contentDescription = "Map rotated ${Units.degrees(deg)} ${Geodesy.cardinal(deg)}. " +
                    (compass?.description ?: "Compass off.")
                stateDescription = if (compass != null) "Compass on" else "Compass off"
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Canvas(Modifier.fillMaxSize()) { drawTape(measurer, deg.toFloat()) }
        Box(
            Modifier.padding(top = 5.dp).background(Alidade.Ink, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
        ) {
            Text(
                buildAnnotatedString {
                    append(Units.degrees(deg))
                    withStyle(Type.eyebrow.toSpanStyle().copy(color = Color.White.copy(alpha = 0.75f), fontSize = 10.sp)) {
                        append("  " + Geodesy.cardinal(deg))
                    }
                },
                style = Type.readout.copy(color = Color.White, fontSize = 18.sp, lineHeight = 20.sp),
            )
        }
        if (compass != null) {
            Column(
                Modifier.align(Alignment.CenterEnd).padding(end = 4.dp).background(Alidade.Paper, RoundedCornerShape(7.dp))
                    .border(1.dp, if (compass.alert) Alidade.Marker else Alidade.Line, RoundedCornerShape(7.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("COMPASS", style = Type.eyebrow.copy(fontSize = 8.sp, letterSpacing = 0.6.sp))
                Text(compass.value, style = Type.number.copy(fontSize = 13.sp, color = if (compass.alert) Alidade.MarkerInk else Alidade.Marker))
            }
        }
    }
}

private fun DrawScope.drawTape(measurer: TextMeasurer, heading: Float) {
    val ppd = PX_PER_DEGREE * density
    val cx = size.width / 2
    val span = (size.width / 2 / ppd).toInt() + 10
    val start = floor((heading - span) / 5f).toInt() * 5
    val label = TextStyle(fontSize = 11.sp, color = Alidade.Ink2, fontFamily = FontFamily.SansSerif)
    var d = start
    while (d <= heading + span) {
        val x = cx + (d - heading) * ppd
        val n = ((d % 360) + 360) % 360
        val major = n % 15 == 0
        val h = (if (major) 11 else 6) * density
        drawLine(if (major) Alidade.Ink else Alidade.Ink3, Offset(x, size.height), Offset(x, size.height - h), (if (major) 1.5f else 1f) * density)
        val text = when (n) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> if (n % 30 == 0) "$n" else null }
        if (text != null) {
            val style = if (text.length == 1) label.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Alidade.Ink) else label
            val layout = measurer.measure(text, style)
            drawText(layout, topLeft = Offset(x - layout.size.width / 2, 8 * density))
        }
        d += 5
    }
    val fade = 22 * density
    drawRect(Brush.horizontalGradient(listOf(Alidade.Glass, Color.Transparent), 0f, fade), size = size.copy(width = fade))
    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Alidade.Glass), size.width - fade, size.width),
        topLeft = Offset(size.width - fade, 0f), size = size.copy(width = fade))
}

private const val MIN_MAJOR_SPACING_DP = 52.0

/**
 * The baseplate's top edge, ruled at true ground distance for the current zoom.
 * [metersPerPixel] must be per physical pixel, the unit Canvas draws in.
 */
@Composable
fun ScaleRulerEdge(metersPerPixel: Double?, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Alidade.Ink2)
    val step = metersPerPixel?.let { ScaleRuler.majorStep(it, MIN_MAJOR_SPACING_DP * LocalDensity.current.density) }
    Canvas(modifier.height(30.dp).testTag("ruler").semantics {
        contentDescription = step?.let { "Scale ruler, major ticks every ${Units.rulerLabel(it.toDouble())}" } ?: "Scale unavailable"
    }) {
        val mpp = metersPerPixel ?: return@Canvas
        val width = minOf(size.width, 260 * density).toDouble()
        val ticks = ScaleRuler.ticks(mpp, width, minMajorSpacing = MIN_MAJOR_SPACING_DP * density)
        ticks.forEachIndexed { i, t ->
            val x = t.offset.toFloat()
            drawLine(if (t.major) Alidade.Ink else Alidade.Ink3, Offset(x, 0f), Offset(x, (if (t.major) 10 else 5) * density),
                (if (t.major) 1.5f else 1f) * density)
            t.label?.let {
                val layout = measurer.measure(it, style)
                val left = if (i == 0) x else x - layout.size.width / 2
                drawText(layout, topLeft = Offset(left, 13 * density))
            }
        }
    }
}
