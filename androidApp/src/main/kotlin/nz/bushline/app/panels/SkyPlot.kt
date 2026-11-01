package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.shared.tracking.GnssSnapshot
import kotlin.math.cos
import kotlin.math.sin

/**
 * Polar sky plot, north up: the rim is the horizon and the centre is overhead. Filled dots were
 * used in the fix; dot size follows C/N0. Satellites without azimuth or elevation are listed, not drawn.
 */
@Composable
fun SkyPlot(snapshot: GnssSnapshot, stale: Boolean, modifier: Modifier = Modifier, size: Dp = 220.dp) {
    val measurer = rememberTextMeasurer()
    val placed = snapshot.satellites.filter { it.azimuthDegrees != null && it.elevationDegrees != null && it.elevationDegrees!! >= 0 }
    Canvas(modifier.size(size).semantics {
        contentDescription = "Sky plot: ${placed.size} satellites with positions, ${placed.count { it.usedInFix }} used in the fix" +
            if (stale) ". Status is stale." else ""
    }) {
        val c = center
        val r = this.size.minDimension / 2 - 22 * density
        listOf(1f, 2f / 3, 1f / 3).forEach { f -> drawCircle(Alidade.Line, r * f, c, style = Stroke(1f * density)) }
        drawLine(Alidade.Line2, Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1f * density)
        drawLine(Alidade.Line2, Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1f * density)
        val label = TextStyle(fontSize = 11.sp, color = Alidade.Ink2, fontWeight = FontWeight.SemiBold)
        listOf("N" to Offset(0f, -1f), "E" to Offset(1f, 0f), "S" to Offset(0f, 1f), "W" to Offset(-1f, 0f)).forEach { (t, d) ->
            val l = measurer.measure(t, label)
            drawText(l, topLeft = Offset(c.x + d.x * (r + 14 * density) - l.size.width / 2, c.y + d.y * (r + 14 * density) - l.size.height / 2))
        }
        val alpha = if (stale) 0.35f else 1f
        placed.forEach { s ->
            val dist = r * (1 - s.elevationDegrees!!.toFloat() / 90f)
            val a = Math.toRadians(s.azimuthDegrees!!).toFloat()
            val p = Offset(c.x + dist * sin(a), c.y - dist * cos(a))
            val radius = (3f + ((s.cn0DbHz ?: 0.0).toFloat() - 15f).coerceIn(0f, 30f) / 6f) * density
            if (s.usedInFix) drawCircle(Alidade.Fix.copy(alpha = alpha), radius, p)
            else drawCircle(Alidade.Ink3.copy(alpha = alpha), radius, p, style = Stroke(1.5f * density))
        }
    }
}
